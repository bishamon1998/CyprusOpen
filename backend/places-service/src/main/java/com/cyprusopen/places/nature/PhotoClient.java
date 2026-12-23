package com.cyprusopen.places.nature;

import static com.cyprusopen.places.nature.NatureConstants.CONNECT_TIMEOUT;
import static com.cyprusopen.places.nature.NatureConstants.MAX_PHOTO_BYTES;
import static com.cyprusopen.places.nature.NatureConstants.MAX_SEARCH_BYTES;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_RADIUS_METRES;
import static com.cyprusopen.places.nature.NatureConstants.PHOTO_WIDTH;
import static com.cyprusopen.places.nature.NatureConstants.READ_TIMEOUT;

import com.cyprusopen.common.http.Upstream;
import java.net.URI;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.HtmlUtils;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Finds and downloads freely licensed photos taken near a point, from Wikimedia Commons. */
@Component
class PhotoClient {
    private final RestClient client;
    private final URI api;
    private final String imageUrlPrefix;
    private final JsonMapper mapper;

    @Autowired
    PhotoClient(RestClient.Builder builder, JsonMapper mapper, @Value("${nature.photos.api-url}") URI api,
                @Value("${nature.photos.image-url-prefix}") String imageUrlPrefix) {
        this.api = Upstream.requireHttpEndpoint(api);
        this.imageUrlPrefix = imageUrlPrefix;
        this.mapper = mapper;
        client = Upstream.restClient(builder, CONNECT_TIMEOUT, READ_TIMEOUT);
    }

    /** A JPEG with the credit its licence asks for. */
    record Photo(byte[] image, String author, String license, String licenseUrl, String pageUrl) {}

    /**
     * The nearest usable photo, empty when there is none. Throws {@link RestClientException} when Commons does not
     * answer as expected (including its rate limit).
     */
    Optional<Photo> near(double latitude, double longitude) {
        var search = UriComponentsBuilder.fromUri(api)
                .queryParam("action", "query").queryParam("format", "json").queryParam("formatversion", 2)
                .queryParam("generator", "geosearch").queryParam("ggsnamespace", 6).queryParam("ggslimit", 10)
                .queryParam("ggsradius", PHOTO_RADIUS_METRES)
                .queryParam("ggscoord", "{coordinates}")
                .queryParam("prop", "imageinfo").queryParam("iiprop", "{properties}")
                .queryParam("iiurlwidth", PHOTO_WIDTH)
                .build(latitude + "|" + longitude, "url|mime|extmetadata");
        var result = mapper.readTree(get(search, MAX_SEARCH_BYTES));
        if (result.has("error")) {
            var error = result.path("error");
            throw new RestClientException("Photo search was refused: " + error.path("code").asString("") + ", "
                    + error.path("info").asString("") + " (at " + latitude + ", " + longitude + ")");
        }
        var pages = new ArrayList<JsonNode>();
        result.path("query").path("pages").forEach(pages::add);
        pages.sort(Comparator.comparingInt(page -> page.path("index").asInt()));
        for (var page : pages) {
            var info = page.path("imageinfo").path(0);
            var metadata = info.path("extmetadata");
            var url = info.path("thumburl").asString("");
            var license = text(metadata, "LicenseShortName");
            if (!info.path("mime").asString("").equals("image/jpeg") || !url.startsWith(imageUrlPrefix)
                    || license == null) continue;
            var image = get(URI.create(url), MAX_PHOTO_BYTES);
            if (image.length < 2 || image[0] != (byte) 0xFF || image[1] != (byte) 0xD8) continue;
            return Optional.of(new Photo(image, text(metadata, "Artist"), license, link(text(metadata, "LicenseUrl")),
                    link(info.path("descriptionurl").asString(""))));
        }
        return Optional.empty();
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
