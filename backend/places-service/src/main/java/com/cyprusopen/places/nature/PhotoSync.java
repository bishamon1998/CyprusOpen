package com.cyprusopen.places.nature;

import static com.cyprusopen.places.nature.NatureConstants.PHOTO_ATTEMPTS;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_BATCH;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_RECHECK_AFTER;

import com.cyprusopen.common.refresh.RefreshJob;
import com.cyprusopen.common.refresh.RefreshResult;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;

/**
 * Downloads a photo for each nature site, a batch at a time. A failed request ends the run; what was saved stays
 * and the next run continues with the remaining sites.
 */
@Service
@Slf4j
class PhotoSync implements RefreshJob {
    private final PhotoClient client;
    private final PhotoStore photos;
    private final NatureStore sites;
    private final Clock clock;
    private final Duration delay;
    private final Duration retryDelay;

    @Autowired
    PhotoSync(PhotoClient client, PhotoStore photos, NatureStore sites, Clock clock,
              @Value("${nature.photos.delay}") Duration delay,
              @Value("${nature.photos.retry-delay}") Duration retryDelay) {
        this.client = client;
        this.photos = photos;
        this.sites = sites;
        this.clock = clock;
        this.delay = delay;
        this.retryDelay = retryDelay;
    }

    @Override
    public String name() {
        return "nature-photos";
    }

    /** A run with nothing to check makes no requests. */
    @Override
    public boolean needsInitialRun() {
        return true;
    }

    @Override
    public RefreshResult refresh() {
        var checked = photos.checkedSince(clock.instant().minus(PHOTO_RECHECK_AFTER));
        var due = sites.read().map(NatureSnapshot::sites).orElse(List.of()).stream()
                .filter(site -> !checked.contains(site.id())).limit(PHOTO_BATCH).toList();
        try {
            for (var site : due) {
                Thread.sleep(delay);
                photos.save(site.id(), find(site).orElse(null), clock.instant());
            }
        } catch (RestClientException | IllegalArgumentException | JacksonException unavailable) {
            log.warn("Nature photos unavailable: {}", unavailable.getMessage());
            return RefreshResult.UNAVAILABLE;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            return RefreshResult.UNAVAILABLE;
        }
        return due.isEmpty() ? RefreshResult.UNCHANGED : RefreshResult.UPDATED;
    }

    /** Each retry waits longer; the last failure is passed on. */
    private Optional<PhotoClient.Photo> find(NatureSnapshot.Site site) throws InterruptedException {
        for (var attempt = 1; ; attempt++) {
            try {
                return client.near(site.latitude(), site.longitude());
            } catch (RestClientException busy) {
                if (attempt == PHOTO_ATTEMPTS) throw busy;
                log.info("Nature photos: retrying after {}", busy.getMessage());
                Thread.sleep(retryDelay.multipliedBy(attempt));
            }
        }
    }
}
