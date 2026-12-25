package com.cyprusopen.places.nature;

import static com.cyprusopen.places.nature.NatureConstants.CONNECT_TIMEOUT;
import static com.cyprusopen.places.nature.NatureConstants.MAX_PHOTO_BYTES;
import static com.cyprusopen.places.nature.NatureConstants.MAX_SEARCH_BYTES;
import static com.cyprusopen.places.nature.NatureConstants.MAX_SEARCH_METRES;
import static com.cyprusopen.places.nature.NatureConstants.PHOTOS_PER_SITE;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_ATTEMPTS;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_CANDIDATES;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_RADIUS_METRES;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_WIDTH;
import static com.cyprusopen.places.nature.NatureConstants.READ_TIMEOUT;

import com.cyprusopen.common.http.Upstream;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds and downloads freely licensed photos taken near a site, from Wikimedia Commons. Every request waits a
 * little first, and a failed one is retried.
 */
@Component
@Slf4j
class PhotoClient {
    private final RestClient client;
    private final URI api;
    private final String imageUrlPrefix;
    private final JsonMapper mapper;
    private final Duration delay;
    private final Duration retryDelay;

    @Autowired
    PhotoClient(RestClient.Builder builder, JsonMapper mapper, @Value("${nature.photos.api-url}") URI api,
                @Value("${nature.photos.image-url-prefix}") String imageUrlPrefix,
                @Value("${nature.photos.delay}") Duration delay,
                @Value("${nature.photos.retry-delay}") Duration retryDelay) {
        this.api = Upstream.requireHttpEndpoint(api);
        this.imageUrlPrefix = imageUrlPrefix;
        this.mapper = mapper;
        this.delay = delay;
        this.retryDelay = retryDelay;
        client = Upstream.restClient(builder, CONNECT_TIMEOUT, READ_TIMEOUT);
    }

    /** A JPEG with the credit its licence asks for. */
    record Photo(byte[] image, String author, String license, String licenseUrl, String pageUrl) {}

    /**
     * Up to {@code PHOTOS_PER_SITE} usable photos taken near the site (for a trail, near any part of its route),
     * nearest first; empty when there is none. Throws {@link RestClientException} when Commons keeps failing
     * (including its rate limit).
     */
    List<Photo> near(NatureSnapshot.Site site) {
        var ids = nearestFiles(SearchArea.of(site));
        if (ids.isEmpty()) return List.of();
        // Looking files up by id does not use the search, which is often busy.
        var details = query()
                .queryParam("pageids", "{ids}")
                .queryParam("prop", "imageinfo").queryParam("iiprop", "{properties}")
                .queryParam("iiurlwidth", PHOTO_WIDTH)
                .build(ids.stream().map(String::valueOf).collect(Collectors.joining("|")), "url|mime|extmetadata");
        var pages = new ArrayList<JsonNode>();
        retrying(() -> json(details)).path("query").path("pages").forEach(pages::add);
        pages.sort(Comparator.comparingInt(page -> ids.indexOf(page.path("pageid").asLong())));
        var photos = new ArrayList<Photo>();
        for (var page : pages) {
            if (photos.size() == PHOTOS_PER_SITE) break;
            var info = page.path("imageinfo").path(0);
            var metadata = info.path("extmetadata");
            var url = info.path("thumburl").asString("");
            var license = text(metadata, "LicenseShortName");
            if (!info.path("mime").asString("").equals("image/jpeg") || !url.startsWith(imageUrlPrefix)
                    || license == null) continue;
            byte[] image;
            try {
                image = retrying(() -> get(URI.create(url), MAX_PHOTO_BYTES));
            } catch (IllegalArgumentException tooLarge) {
                log.info("Nature photos: skipped {}: {}", url, tooLarge.getMessage());
                continue;
            }
            if (image.length < 2 || image[0] != (byte) 0xFF || image[1] != (byte) 0xD8) continue;
            photos.add(new Photo(image, text(metadata, "Artist"), license, link(text(metadata, "LicenseUrl")),
                    link(info.path("descriptionurl").asString(""))));
        }
        return photos;
    }

    /** One search covers the whole site; its results are then measured against the route. */
    private List<Long> nearestFiles(SearchArea area) {
        var search = query()
                .queryParam("list", "geosearch").queryParam("gsnamespace", 6).queryParam("gslimit", 500)
                .queryParam("gsradius", Math.min(MAX_SEARCH_METRES, (int) Math.ceil(area.reach()) + PHOTO_RADIUS_METRES))
                .queryParam("gscoord", "{coordinates}")
                .build(area.latitude() + "|" + area.longitude());
        record Candidate(long id, double distance) {}
        var files = new ArrayList<Candidate>();
        for (var file : retrying(() -> json(search)).path("query").path("geosearch")) {
            files.add(new Candidate(file.path("pageid").asLong(),
                    area.distance(file.path("lat").asDouble(), file.path("lon").asDouble())));
        }
        return files.stream().filter(file -> file.distance() <= PHOTO_RADIUS_METRES)
                .sorted(Comparator.comparingDouble(Candidate::distance)).limit(PHOTO_CANDIDATES)
                .map(Candidate::id).toList();
    }

    private UriComponentsBuilder query() {
        return UriComponentsBuilder.fromUri(api)
                .queryParam("action", "query").queryParam("format", "json").queryParam("formatversion", 2);
    }

    private JsonNode json(URI uri) {
        var result = mapper.readTree(get(uri, MAX_SEARCH_BYTES));
        if (result.has("error")) {
            var error = result.path("error");
            throw new RestClientException("Photo search was refused: " + error.path("code").asString("") + ", "
                    + error.path("info").asString(""));
        }
        return result;
    }

    /** Each retry waits longer; the last failure is passed on. */
    private <T> T retrying(Supplier<T> request) {
        for (var attempt = 1; ; attempt++) {
            pause(delay);
            try {
                return request.get();
            } catch (RestClientException failed) {
                if (attempt == PHOTO_ATTEMPTS) throw failed;
                log.info("Nature photos: retrying after {}", failed.getMessage());
                pause(retryDelay.multipliedBy(attempt));
            }
        }
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Stopped while downloading photos", stopped);
        }
    }

    private byte[] get(URI uri, int maxBytes) {
        var response = Upstream.fetch(client.get().uri(uri), maxBytes);
        if (!response.ok()) throw new RestClientException("Wikimedia Commons returned " + response.status());
        return response.body();
    }

    /** Commons metadata values may carry HTML; only the text is kept. */
    private static String text(JsonNode metadata, String key) {
        var value = HtmlUtils.htmlUnescape(metadata.path(key).path("value").asString("").replaceAll("<[^>]*>", ""))
                .strip();
        return value.isEmpty() ? null : value;
    }

    private static String link(String url) {
        return url != null && url.startsWith("https://") ? url : null;
    }
}
