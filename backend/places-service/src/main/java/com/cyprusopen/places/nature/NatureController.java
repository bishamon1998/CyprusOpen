package com.cyprusopen.places.nature;

import static com.cyprusopen.places.nature.NatureConstants.LICENSE;
import static com.cyprusopen.places.nature.NatureConstants.LICENSE_URL;
import static com.cyprusopen.places.nature.NatureConstants.SOURCE_NAME;
import static com.cyprusopen.places.nature.NatureConstants.SOURCE_URL;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Picnic sites, camping sites and nature trails in the state forests. Serves stored data only. */
@RestController
@RequiredArgsConstructor(onConstructor_ = @Autowired)
class NatureController {
    private final NatureStore store;
    private final PhotoStore photos;

    @GetMapping("/api/v1/nature")
    ResponseEntity<Response> nature() {
        var snapshot = store.read();
        var source = new Source(SOURCE_NAME, SOURCE_URL, LICENSE, LICENSE_URL,
                snapshot.map(NatureSnapshot::publishedAt).orElse(null),
                snapshot.map(NatureSnapshot::retrievedAt).orElse(null));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Response(source, snapshot.map(NatureSnapshot::sites).orElse(List.of()),
                        photos.credits()));
    }

    @GetMapping("/api/v1/nature/photos/{siteId}/{position}")
    ResponseEntity<byte[]> photo(@PathVariable String siteId, @PathVariable int position) {
        return photos.image(siteId, position)
                .map(image -> ResponseEntity.ok().contentType(MediaType.IMAGE_JPEG)
                        .cacheControl(CacheControl.maxAge(Duration.ofDays(1)).cachePublic()).body(image))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /** {@code photos}: credits by site id in display order, only for sites with stored photos. */
    record Response(Source source, List<NatureSnapshot.Site> sites, Map<String, List<PhotoStore.Credit>> photos) {}
    /** {@code publishedAt}: when the source last changed its files; {@code retrievedAt}: the last download. */
    record Source(String name, String url, String license, String licenseUrl, Instant publishedAt,
                  Instant retrievedAt) {}
}
