package com.cyprusopen.places.nature;

import static org.assertj.core.api.Assertions.assertThat;

import com.cyprusopen.common.refresh.RefreshResult;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Imports trimmed copies of the real Department of Forests files (four picnic site points of which two are one site,
 * the six camping sites, five trails in eight route placemarks) and serves them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Testcontainers
class NatureApiIT {
    static final AtomicReference<String> mode = new AtomicReference<>("ok");
    /** This many next photo searches answer that Commons is too busy. */
    static final AtomicInteger busy = new AtomicInteger();
    /** Where the photo source has its files. */
    static volatile double[] filesAt = {0, 0};
    /** First and last id of those files. */
    static volatile int[] files = {1, 6};
    static final HttpServer upstream;

    static {
        try {
            upstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            upstream.createContext("/files/", exchange -> {
                var file = exchange.getRequestURI().getPath().substring("/files/".length());
                byte[] body = null;
                if (mode.get().equals("invalid") && file.endsWith(".kml")) {
                    body = "<html><body>Maintenance</body></html>".getBytes(StandardCharsets.UTF_8);
                } else if (!mode.get().equals("unavailable") && file.matches("[A-Za-z_0-9]+\\.(kml|kmz|csv)")) {
                    try (var input = NatureApiIT.class.getResourceAsStream("/nature/" + file)) {
                        if (input != null) body = input.readAllBytes();
                    }
                }
                if (body == null) {
                    exchange.sendResponseHeaders(404, -1);
                } else {
                    // The newest file decides the source date: the camping catalogue here.
                    exchange.getResponseHeaders().set("Last-Modified", file.endsWith("Catalogue_0.csv")
                            ? "Fri, 01 Mar 2024 09:30:00 GMT" : "Mon, 23 Oct 2023 03:56:43 GMT");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            });
            var photo = new byte[] {(byte) 0xFF, (byte) 0xD8, 1, 2, 3};
            upstream.createContext("/commons/", exchange -> {
                var base = "http://127.0.0.1:" + upstream.getAddress().getPort() + "/commons/";
                var search = exchange.getRequestURI().getPath().endsWith("api.php");
                var query = String.valueOf(exchange.getRequestURI().getQuery());
                byte[] body;
                if (!search) {
                    body = photo;
                } else if (query.contains("list=geosearch")) {
                    // Files at the end of the Pipis trail, far from its start, and one too far from any trail.
                    body = """
                            {"query":{"geosearch":[{"pageid":99,"lat":35.5,"lon":33.9},%s]}}
                            """.formatted(IntStream.rangeClosed(files[0], files[1])
                                    .mapToObj(id -> "{\"pageid\":%d,\"lat\":%s,\"lon\":%s}"
                                            .formatted(id, filesAt[0] + id * 0.0001, filesAt[1]))
                                    .collect(Collectors.joining(","))).getBytes(StandardCharsets.UTF_8);
                } else {
                    // Usable photos, not in the order asked for.
                    assertThat(query).contains("pageids=" + IntStream.rangeClosed(files[0], files[1])
                            .mapToObj(String::valueOf).collect(Collectors.joining("|")) + "&");
                    var pages = IntStream.rangeClosed(files[0], files[1]).map(id -> files[0] + files[1] - id).mapToObj(id -> """
                            {"pageid":%d,"imageinfo":[{"mime":"image/jpeg","thumburl":"%s%d.jpg",
                              "descriptionurl":"https://commons.wikimedia.org/wiki/File:%d.jpg","extmetadata":{
                              "Artist":{"value":"<a href='x'>Maria &amp; co</a> %d"},
                              "LicenseShortName":{"value":"CC BY-SA 4.0"}}}]}
                            """.formatted(id, base, id, id, id)).collect(Collectors.joining(","));
                    body = ("{\"query\":{\"pages\":[" + pages + "]}}").getBytes(StandardCharsets.UTF_8);
                }
                if (search && busy.getAndUpdate(left -> Math.max(0, left - 1)) > 0) {
                    body = "{\"error\":{\"code\":\"cirrussearch-too-busy-error\"}}".getBytes(StandardCharsets.UTF_8);
                }
                if (mode.get().equals("limited")) {
                    exchange.sendResponseHeaders(429, -1);
                } else {
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
                exchange.close();
            });
            upstream.start();
        } catch (IOException error) {
            throw new ExceptionInInitializerError(error);
        }
    }

    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-bookworm")
            .withDatabaseName("parking").withUsername("parking_app").withPassword("integration-test-only")
            .withInitScript("parking-schema.sql");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("nature.files-url", () -> "http://127.0.0.1:" + upstream.getAddress().getPort() + "/files/");
        registry.add("nature.photos.api-url",
                () -> "http://127.0.0.1:" + upstream.getAddress().getPort() + "/commons/api.php");
        registry.add("nature.photos.image-url-prefix",
                () -> "http://127.0.0.1:" + upstream.getAddress().getPort() + "/commons/");
        registry.add("nature.photos.delay", () -> "0s");
        registry.add("nature.photos.retry-delay", () -> "0s");
        registry.add("nature.photos.pass-pause", () -> "0s");
        registry.add("parking.datasource.url", () -> postgres.getJdbcUrl()
                + (postgres.getJdbcUrl().contains("?") ? "&" : "?") + "currentSchema=parking");
        registry.add("parking.datasource.username", postgres::getUsername);
        registry.add("parking.datasource.password", postgres::getPassword);
    }

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper mapper;

    @Autowired
    private NatureSync sync;

    @Autowired
    private PhotoSync photoSync;

    @Autowired
    private JdbcClient jdbc;

    @AfterAll
    static void stopUpstream() {
        upstream.stop(0);
    }

    @BeforeEach
    void emptyStoreAndHealthySource() {
        jdbc.sql("DELETE FROM nature_sites").update();
        jdbc.sql("DELETE FROM nature_photos").update();
        mode.set("ok");
    }

    @Test
    void downloadsPhotosAlongTheTrailWithCreditsAndResumesAfterTheRateLimit() throws Exception {
        assertThat(sync.refresh()).isEqualTo(RefreshResult.UPDATED);
        var trail = site(get().get("sites"), "Pipis");
        filesAt = northernmost(trail);
        // Two more usable photos than a site keeps.
        files = new int[] {1, 22};
        // More than the search radius from the start, so only a search along the route finds the files.
        assertThat(filesAt[0] - trail.get("latitude").asDouble()).isGreaterThan(0.006);
        mode.set("limited");
        assertThat(photoSync.refresh()).isEqualTo(RefreshResult.UNAVAILABLE);
        assertThat(get().get("photos").size()).isZero();

        mode.set("ok");
        busy.set(3);
        assertThat(photoSync.refresh()).isEqualTo(RefreshResult.UPDATED);
        assertThat(photoSync.refresh()).isEqualTo(RefreshResult.UNCHANGED);
        var response = get();
        assertThat(response.get("photos").has(site(response.get("sites"), "Rizoelia").get("id").asString())).isFalse();
        var id = trail.get("id").asString();
        var photos = response.get("photos").get(id);
        assertThat(photos.size()).isEqualTo(20);
        assertThat(photos.get(0).get("author").asString()).isEqualTo("Maria & co 1");
        assertThat(photos.get(19).get("author").asString()).isEqualTo("Maria & co 20");
        var image = photo(id, 19);
        assertThat(image.statusCode()).isEqualTo(200);
        assertThat(image.body()).startsWith((byte) 0xFF, (byte) 0xD8);
        assertThat(photo(id, 20).statusCode()).isEqualTo(404);

        // A later check that finds only one other photo puts it first and keeps the stored ones.
        files = new int[] {23, 23};
        checkAgain();
        assertThat(authors(id)).hasSize(20).startsWith("Maria & co 23", "Maria & co 1").endsWith("Maria & co 19");
        // One that finds nothing changes nothing.
        filesAt = new double[] {0, 0};
        checkAgain();
        assertThat(authors(id)).hasSize(20).startsWith("Maria & co 23");
        assertThat(photo(id, 19).body()).startsWith((byte) 0xFF, (byte) 0xD8);
    }

    private void checkAgain() {
        jdbc.sql("UPDATE nature_photos SET checked_at = TIMESTAMPTZ '1970-01-01 00:00:00+00'").update();
        assertThat(photoSync.refresh()).isEqualTo(RefreshResult.UPDATED);
    }

    private List<String> authors(String siteId) throws Exception {
        var authors = new ArrayList<String>();
        get().get("photos").get(siteId).forEach(photo -> authors.add(photo.get("author").asString()));
        return authors;
    }

    private static double[] northernmost(JsonNode trail) {
        var found = new double[] {0, 0};
        for (var line : trail.get("route")) {
            for (var point : line) {
                if (point.get(0).asDouble() > found[0]) {
                    found = new double[] {point.get(0).asDouble(), point.get(1).asDouble()};
                }
            }
        }
        return found;
    }

    private HttpResponse<byte[]> photo(String siteId, int position) throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create(
                    "http://localhost:" + port + "/api/v1/nature/photos/" + siteId + "/" + position)).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
        }
    }

    @Test
    void importsPicnicCampingAndTrailsWithFullGreekNames() throws Exception {
        assertThat(get().get("sites").size()).isZero();
        assertThat(sync.needsInitialRun()).isTrue();

        assertThat(sync.refresh()).isEqualTo(RefreshResult.UPDATED);
        assertThat(sync.needsInitialRun()).isFalse();
        var response = get();
        assertThat(response.get("source").get("publishedAt").asString()).isEqualTo("2024-03-01T09:30:00Z");
        assertThat(response.get("source").get("retrievedAt").isNull()).isFalse();
        var sites = response.get("sites");

        // Four Almyrolivado points and two Platania points are one site each.
        assertThat(names(sites, "picnic")).containsExactly("Agioi Anargyroi", "Rizoelia", "Platania", "Almyrolivado");
        assertThat(site(sites, "Rizoelia").get("greekName").isNull()).isTrue();
        assertThat(site(sites, "Agioi Anargyroi").get("greekName").asString()).isEqualTo("Άγιοι Ανάργυροι");

        // The KMZ cuts Greek names; the catalogue completes them and adds the capacity.
        assertThat(names(sites, "camping")).containsExactly("Polis", "Stavros", "Kampi tou Kaloirou", "Troodos",
                "Platania", "Governor's Beach");
        // Its fields are swapped in the source, and its cut Greek name is not in the catalogue.
        assertThat(site(sites, "Governor's Beach").get("greekName").asString()).isEqualTo("Ακτή του Κυβε…");
        assertThat(site(sites, "Polis").get("greekName").asString()).isEqualTo("Πόλις Χρυσοχούς");
        assertThat(site(sites, "Stavros").get("greekName").asString()).isEqualTo("Σταυρός Ψώκας");
        assertThat(site(sites, "Platania").get("capacity").asInt()).isEqualTo(600);
        assertThat(site(sites, "Troodos").get("greekName").asString()).isEqualTo("Τρόοδος");

        // Four route pieces of the sea caves trail are one trail; Pipis keeps its 23 lines.
        assertThat(names(sites, "trail")).containsExactly("Kakokefakos Mantra Kambiou", "Pipis",
                "Ayioi Anargyroi - Sea Caves", "Afroditi", "Afroditi (KG)");
        // Two trails share the name Aphrodite, 160 km apart: one in Akamas, one at Cape Greco.
        assertThat(sites.findValues("greekName").stream().filter(name -> name.asString("").equals("Αφροδίτη"))).hasSize(2);
        var caves = site(sites, "Ayioi Anargyroi - Sea Caves");
        assertThat(caves.get("greekName").asString()).isEqualTo("Άγιοι Ανάργυροι - Θαλασσινές Σπηλιές");
        assertThat(caves.get("route").size()).isEqualTo(4);
        assertThat(caves.get("lengthKm").asDouble()).isEqualTo(3.8);
        var cut = site(sites, "Kakokefakos Mantra Kambiou");
        assertThat(cut.get("greekName").asString()).isEqualTo("Κακοκέφαλος - Μάντρα του Καμπιού");
        assertThat(cut.get("lengthKm").asDouble()).isEqualTo(5.1);
        var pipis = site(sites, "Pipis");
        assertThat(pipis.get("route").size()).isEqualTo(23);
        var start = pipis.get("route").get(0).get(0);
        assertThat(pipis.get("latitude").asDouble()).isEqualTo(start.get(0).asDouble());
        assertThat(start.get(0).asDouble()).isBetween(34.0, 36.0);
        assertThat(start.get(1).asDouble()).isBetween(32.0, 35.0);
        // Simplified: the 440-point Kakokefalos line keeps far fewer points.
        assertThat(cut.get("route").get(0).size()).isBetween(20, 300);
    }

    @Test
    void sourceFailuresKeepTheLastSites() throws Exception {
        assertThat(sync.refresh()).isEqualTo(RefreshResult.UPDATED);
        var stored = get();
        mode.set("invalid");
        assertThat(sync.refresh()).isEqualTo(RefreshResult.INVALID);
        mode.set("unavailable");
        assertThat(sync.refresh()).isEqualTo(RefreshResult.UNAVAILABLE);
        assertThat(get()).isEqualTo(stored);
    }

    private JsonNode get() throws Exception {
        try (var client = HttpClient.newHttpClient()) {
            var response = client.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/nature"))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertThat(response.statusCode()).isEqualTo(200);
            return mapper.readTree(response.body());
        }
    }

    private static java.util.List<String> names(JsonNode sites, String kind) {
        var names = new java.util.ArrayList<String>();
        for (var site : sites) if (site.get("kind").asString().equals(kind)) names.add(site.get("name").asString());
        return names;
    }

    private static JsonNode site(JsonNode sites, String name) {
        JsonNode found = null;
        for (var site : sites) {
            // Camping sites are listed after picnic sites, so a shared name resolves to the camping site.
            if (site.get("name").asString().equals(name)) found = site;
        }
        return found;
    }
}
