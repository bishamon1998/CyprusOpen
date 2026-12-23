package com.cyprusopen.places.nature;

import com.cyprusopen.places.PlacesDatabase;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Downloaded photos of nature sites ({@code nature_photos} table). */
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

    /** {@code photo} is null when none was found. */
    void save(String siteId, PhotoClient.Photo photo, Instant checkedAt) {
        jdbc.sql("""
                INSERT INTO nature_photos (site_id, image, author, license, license_url, page_url, checked_at)
                VALUES (:site, :image, :author, :license, :licenseUrl, :pageUrl, :checked)
                ON CONFLICT (site_id) DO UPDATE SET image = EXCLUDED.image, author = EXCLUDED.author,
                  license = EXCLUDED.license, license_url = EXCLUDED.license_url, page_url = EXCLUDED.page_url,
                  checked_at = EXCLUDED.checked_at
                """)
                .param("site", siteId)
                .param("image", photo == null ? null : photo.image(), java.sql.Types.BINARY)
                .param("author", photo == null ? null : photo.author(), java.sql.Types.VARCHAR)
                .param("license", photo == null ? null : photo.license(), java.sql.Types.VARCHAR)
                .param("licenseUrl", photo == null ? null : photo.licenseUrl(), java.sql.Types.VARCHAR)
                .param("pageUrl", photo == null ? null : photo.pageUrl(), java.sql.Types.VARCHAR)
                .param("checked", Timestamp.from(checkedAt))
                .update();
    }

    /** Credits of the stored photos by site id. */
    Map<String, Credit> credits() {
        var credits = new LinkedHashMap<String, Credit>();
        jdbc.sql("""
                SELECT site_id, author, license, license_url, page_url FROM nature_photos
                WHERE image IS NOT NULL ORDER BY site_id
                """)
                .query(rs -> {
                    credits.put(rs.getString("site_id"), new Credit(rs.getString("author"), rs.getString("license"),
                            rs.getString("license_url"), rs.getString("page_url")));
                });
        return credits;
    }

    Optional<byte[]> image(String siteId) {
        return jdbc.sql("SELECT image FROM nature_photos WHERE site_id = :site AND image IS NOT NULL")
                .param("site", siteId).query((rs, row) -> rs.getBytes(1)).optional();
    }
}
