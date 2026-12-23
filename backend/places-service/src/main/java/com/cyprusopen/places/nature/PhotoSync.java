package com.cyprusopen.places.nature;

import static com.cyprusopen.places.nature.NatureConstants.PHOTO_FAILURES_TO_STOP;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_PASSES;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_RECHECK_AFTER;

import com.cyprusopen.common.refresh.RefreshJob;
import com.cyprusopen.common.refresh.RefreshResult;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;

/**
 * Downloads photos for all nature sites not checked recently, in one run. Sites that fail are tried again after a
 * pause; whatever is still missing is left for the next run.
 */
@Service
@Slf4j
class PhotoSync implements RefreshJob {
    private final PhotoClient client;
    private final PhotoStore photos;
    private final NatureStore sites;
    private final Clock clock;
    private final Duration passPause;

    @Autowired
    PhotoSync(PhotoClient client, PhotoStore photos, NatureStore sites, Clock clock,
              @Value("${nature.photos.pass-pause}") Duration passPause) {
        this.client = client;
        this.photos = photos;
        this.sites = sites;
        this.clock = clock;
        this.passPause = passPause;
    }

    @Override
    public String name() {
        return "nature-photos";
    }

    @Override
    public boolean longRunning() {
        return true;
    }

    /** A run with nothing to check makes no requests. */
    @Override
    public boolean needsInitialRun() {
        return true;
    }

    @Override
    public RefreshResult refresh() {
        var due = due();
        if (due.isEmpty()) return RefreshResult.UNCHANGED;
        for (var pass = 1; ; pass++) {
            if (download(due)) return RefreshResult.UPDATED;
            if (pass == PHOTO_PASSES) return RefreshResult.UNAVAILABLE;
            try {
                Thread.sleep(passPause);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                return RefreshResult.UNAVAILABLE;
            }
            due = due();
        }
    }

    private List<NatureSnapshot.Site> due() {
        var checked = photos.checkedSince(clock.instant().minus(PHOTO_RECHECK_AFTER));
        return sites.read().map(NatureSnapshot::sites).orElse(List.of()).stream()
                .filter(site -> !checked.contains(site.id())).toList();
    }

    /** True when every site was checked. */
    private boolean download(List<NatureSnapshot.Site> due) {
        var complete = true;
        var failuresInARow = 0;
        for (var site : due) {
            try {
                photos.save(site.id(), client.near(site.latitude(), site.longitude()), clock.instant());
                failuresInARow = 0;
            } catch (RestClientException | JacksonException unavailable) {
                log.warn("Nature photos unavailable for {}: {}", site.id(), unavailable.getMessage());
                complete = false;
                if (++failuresInARow == PHOTO_FAILURES_TO_STOP) break;
            }
        }
        return complete;
    }
}
