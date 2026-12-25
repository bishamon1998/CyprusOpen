package com.cyprusopen.places.nature;

import static com.cyprusopen.places.nature.NatureConstants.PHOTOS_PER_SITE;

import com.cyprusopen.places.PlacesDatabase;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Downloaded photos of nature sites ({@code nature_photos} table), several per site. */
@Repository
@DependsOn(PlacesDatabase.LIQUIBASE)
class PhotoStore {
    private final JdbcClient jdbc;

    @Autowired
    PhotoStore(@Qualifier(PlacesDatabase.JDBC) JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    record Credit(String author, String license, String licenseUrl, String pageUrl) {}

    Set<String> checkedSince(Instant since) {
        return jdbc.sql("SELECT site_id FROM nature_photos WHERE checked_at > :since")
                .param("since", Timestamp.from(since))
                .query(String.class).list().stream().collect(Collectors.toSet());
    }

    /**
     * Stores the photos found for a site, in the given order. Photos stored earlier but not found this time follow
     * them while there is room: a busy Commons may answer with an incomplete list. A site without photos keeps one
     * row with no image, which records that it was checked. Positions are overwritten before the surplus is
     * removed, so a reader never finds the site empty in between.
     */
    void save(String siteId, List<PhotoClient.Photo> found, Instant checkedAt) {
        var pages = found.stream().map(PhotoClient.Photo::pageUrl).collect(Collectors.toSet());
        var photos = Stream.concat(found.stream(),
                        stored(siteId).stream().filter(photo -> !pages.contains(photo.pageUrl())))
                .limit(PHOTOS_PER_SITE).toList();
        for (var position = 0; position < Math.max(1, photos.size()); position++) {
            var photo = position < photos.size() ? photos.get(position) : null;
            jdbc.sql("""
                    INSERT INTO nature_photos
                      (site_id, position, image, author, license, license_url, page_url, checked_at)
                    VALUES (:site, :position, :image, :author, :license, :licenseUrl, :pageUrl, :checked)
                    ON CONFLICT (site_id, position) DO UPDATE SET image = EXCLUDED.image, author = EXCLUDED.author,
                      license = EXCLUDED.license, license_url = EXCLUDED.license_url, page_url = EXCLUDED.page_url,
                      checked_at = EXCLUDED.checked_at
                    """)
                    .param("site", siteId)
                    .param("position", position)
                    .param("image", photo == null ? null : photo.image(), java.sql.Types.BINARY)
                    .param("author", photo == null ? null : photo.author(), java.sql.Types.VARCHAR)
                    .param("license", photo == null ? null : photo.license(), java.sql.Types.VARCHAR)
                    .param("licenseUrl", photo == null ? null : photo.licenseUrl(), java.sql.Types.VARCHAR)
                    .param("pageUrl", photo == null ? null : photo.pageUrl(), java.sql.Types.VARCHAR)
                    .param("checked", Timestamp.from(checkedAt))
                    .update();
        }
        jdbc.sql("DELETE FROM nature_photos WHERE site_id = :site AND position >= :count")
                .param("site", siteId).param("count", Math.max(1, photos.size())).update();
    }

    private List<PhotoClient.Photo> stored(String siteId) {
        return jdbc.sql("""
                SELECT image, author, license, license_url, page_url FROM nature_photos
                WHERE site_id = :site AND image IS NOT NULL ORDER BY position
                """)
                .param("site", siteId)
                .query((rs, row) -> new PhotoClient.Photo(rs.getBytes("image"), rs.getString("author"),
                        rs.getString("license"), rs.getString("license_url"), rs.getString("page_url")))
                .list();
    }

    /** Credits of the stored photos by site id; the index in each list is the photo's position. */
    Map<String, List<Credit>> credits() {
        var credits = new LinkedHashMap<String, List<Credit>>();
        jdbc.sql("""
                SELECT site_id, author, license, license_url, page_url FROM nature_photos
                WHERE image IS NOT NULL ORDER BY site_id, position
                """)
                .query(rs -> {
                    credits.computeIfAbsent(rs.getString("site_id"), site -> new ArrayList<>())
                            .add(new Credit(rs.getString("author"), rs.getString("license"),
                                    rs.getString("license_url"), rs.getString("page_url")));
                });
        return credits;
    }

    Optional<byte[]> image(String siteId, int position) {
        return jdbc.sql("""
                SELECT image FROM nature_photos
                WHERE site_id = :site AND position = :position AND image IS NOT NULL
                """)
                .param("site", siteId).param("position", position)
                .query((rs, row) -> rs.getBytes(1)).optional();
    }
}
