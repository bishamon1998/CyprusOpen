package com.cyprusopen.places.nature;

import static com.cyprusopen.places.nature.NatureConstants.CONNECT_TIMEOUT;
import static com.cyprusopen.places.nature.NatureConstants.MAX_PHOTO_BYTES;
import static com.cyprusopen.places.nature.NatureConstants.MAX_SEARCH_BYTES;
import static com.cyprusopen.places.nature.NatureConstants.PHOTOS_PER_SITE;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_ATTEMPTS;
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
 * Finds and downloads freely licensed photos taken near a point, from Wikimedia Commons. Every request waits a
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
     * Up to {@code PHOTOS_PER_SITE} usable photos, nearest first; empty when there is none. Throws
     * {@link RestClientException} when Commons keeps failing (including its rate limit).
     */
    List<Photo> near(double latitude, double longitude) {
        var search = UriComponentsBuilder.fromUri(api)
                .queryParam("action", "query").queryParam("format", "json").queryParam("formatversion", 2)
                .queryParam("generator", "geosearch").queryParam("ggsnamespace", 6).queryParam("ggslimit", 20)
                .queryParam("ggsradius", PHOTO_RADIUS_METRES)
                .queryParam("ggscoord", "{coordinates}")
                .queryParam("prop", "imageinfo").queryParam("iiprop", "{properties}")
                .queryParam("iiurlwidth", PHOTO_WIDTH)
                .build(latitude + "|" + longitude, "url|mime|extmetadata");
        var result = retrying(() -> search(search));
        var pages = new ArrayList<JsonNode>();
        result.path("query").path("pages").forEach(pages::add);
        pages.sort(Comparator.comparingInt(page -> page.path("index").asInt()));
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

    private JsonNode search(URI uri) {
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
