package edu.campus.lab.booking;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BookingIT {
    private static final String SCHEMA = "lab_it_" + UUID.randomUUID().toString().replace("-", "");
    private static PostgreSQLContainer<?> postgres;
    private final HttpClient client =
            HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    @Autowired private JdbcClient db;
    @Autowired private ObjectMapper json;
    @LocalServerPort private int port;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        String url = System.getenv("LAB_TEST_JDBC");
        String user = System.getenv().getOrDefault("LAB_TEST_USER", "postgres");
        String password = System.getenv().getOrDefault("LAB_TEST_PASSWORD", "");
        if (url == null || url.isBlank()) {
            postgres = new PostgreSQLContainer<>("postgres:17.10");
            postgres.start();
            url = postgres.getJdbcUrl();
            user = postgres.getUsername();
            password = postgres.getPassword();
        }
        String schemaUrl =
                url + (url.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA + ",public";
        String databaseUser = user;
        String databasePassword = password;
        properties.add("spring.datasource.url", () -> schemaUrl);
        properties.add("spring.datasource.username", () -> databaseUser);
        properties.add("spring.datasource.password", () -> databasePassword);
        properties.add("spring.flyway.default-schema", () -> SCHEMA);
        properties.add("lab.fixed-now", () -> "2030-04-08T03:00:00Z");
    }

    @AfterAll
    static void stopContainer() {
        if (postgres != null) {
            postgres.stop();
        }
    }

    @BeforeEach
    void resetBookings() {
        db.sql("DELETE FROM booking_event").update();
        db.sql("DELETE FROM booking_request").update();
        db.sql("DELETE FROM lab_slot WHERE kind = 'BOOKING'").update();
    }

    @Test
    void migratesAnEmptySchemaAndSeedsTheLab() throws Exception {
        assertThat(
                        db.sql(
                                        """
                SELECT version FROM flyway_schema_history WHERE success AND version IS NOT NULL
                ORDER BY installed_rank
                """)
                                .query(String.class)
                                .list())
                .containsExactly("1", "2");
        assertThat(request(client, "GET", "/api/equipment", 1, null, null).body())
                .hasSize(4)
                .anySatisfy(item -> assertThat(item.path("assetTag").asText()).isEqualTo("SOL-01"));
        var day =
                request(
                        client,
                        "GET",
                        "/api/equipment/2/availability?date=2030-04-08",
                        1,
                        null,
                        null);
        assertThat(day.body().path("openingHours").path("opens").asText()).isEqualTo("09:00:00");
        assertThat(day.body().at("/blocked/0/reason").asText()).isEqualTo("Tip replacement");
        assertThat(day.body().at("/blocked/0/startsAt").asText()).isEqualTo("2030-04-08T05:30:00Z");
    }

    @Test
    void rendersTheEmptyScheduleWithMaintenanceInTheCorrectTimelineRange() throws Exception {
        var response =
                client.send(
                        HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body())
                .contains(
                        "No reservations for this day",
                        "Tip replacement",
                        "left:25.0000%;width:25.0000%",
                        "left:62.5000%;width:18.7500%");
    }

    @Test
    void bookingAndCancellationRedirectToTheSameIsoDate() throws Exception {
        var booked =
                submitScheduleForm(
                        "/schedule/bookings",
                        "date=2030-04-09&borrower=1&equipmentId=1&start=09%3A00&end=10%3A00&key=ui-key");
        assertThat(booked.statusCode()).isBetween(300, 399);
        var location = URI.create(booked.headers().firstValue("Location").orElseThrow());
        assertThat(location.getQuery()).contains("date=2030-04-09", "confirmation=");
        var reference =
                db.sql("SELECT booking_id FROM booking_request WHERE request_key = 'ui-key'")
                        .query(UUID.class)
                        .single();
        var cancelled =
                submitScheduleForm(
                        "/schedule/cancel", "date=2030-04-09&borrower=1&reference=" + reference);
        assertThat(cancelled.statusCode()).isBetween(300, 399);
        assertThat(cancelled.headers().firstValue("Location"))
                .hasValueSatisfying(
                        value -> {
                            assertThat(value).doesNotContain(";jsessionid");
                            assertThat(URI.create(value).getQuery()).contains("date=2030-04-09");
                        });
    }

    private HttpResponse<String> submitScheduleForm(String path, String form) throws Exception {
        return client.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .header("Content-Type", "application/x-www-form-urlencoded")
                        .POST(HttpRequest.BodyPublishers.ofString(form))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void differentKeysAndOverlappingRequestsLeaveExactlyOneActiveRowAndEvent() throws Exception {
        var first = body(1, "09:00", "10:00");
        var second = body(1, "09:30", "10:30");
        var results = race(1, "race-a", first, 2, "race-b", second);
        assertThat(results).extracting(Reply::status).containsExactlyInAnyOrder(201, 409);
        Reply loser =
                results.stream().filter(result -> result.status() == 409).findFirst().orElseThrow();
        assertThat(loser.body().path("code").asText()).isEqualTo("slot-conflict");
        assertThat(loser.headers().firstValue("Content-Type"))
                .hasValueSatisfying(
                        value -> assertThat(value).startsWith("application/problem+json"));
        assertThat(count("lab_slot", "kind = 'BOOKING' AND cancelled_at IS NULL")).isEqualTo(1);
        assertThat(count("booking_request", "true")).isEqualTo(1);
        assertThat(count("booking_event", "event_type = 'CREATED'")).isEqualTo(1);
    }

    @Test
    void concurrentSameKeyCreatesOneReceiptAndOneEvent() throws Exception {
        var payload = body(1, "09:00", "10:00");
        var results = race(1, "same", payload, 1, "same", payload);
        assertThat(results).extracting(Reply::status).containsExactlyInAnyOrder(201, 200);
        assertThat(results.get(0).body()).isEqualTo(results.get(1).body());
        var replay =
                results.stream().filter(result -> result.status() == 200).findFirst().orElseThrow();
        assertThat(replay.headers().firstValue("Idempotency-Replayed")).hasValue("true");
        assertThat(post(1, "same", body(1, "10:00", "11:00")).body().path("code").asText())
                .isEqualTo("idempotency-conflict");
        assertThat(count("lab_slot", "kind = 'BOOKING' AND cancelled_at IS NULL")).isEqualTo(1);
        assertThat(count("booking_request", "true")).isEqualTo(1);
        assertThat(count("booking_event", "event_type = 'CREATED'")).isEqualTo(1);
    }

    @Test
    void cancellationReleasesSlotAndKeepsHistoryAndOriginalReceipt() throws Exception {
        var payload = body(1, "09:00", "10:00");
        var booked = post(1, "reuse", payload);
        String path = booked.headers().firstValue("Location").orElseThrow();
        assertThat(request(client, "GET", path, 2, null, null).status()).isEqualTo(404);
        assertThat(request(client, "GET", path, 1, null, null).body().path("status").asText())
                .isEqualTo("ACTIVE");
        for (int repeat = 0; repeat < 2; repeat++) {
            assertThat(
                            request(client, "DELETE", path, 1, null, null)
                                    .body()
                                    .path("status")
                                    .asText())
                    .isEqualTo("CANCELLED");
        }
        assertThat(post(1, "reuse", payload).body()).isEqualTo(booked.body());
        assertThat(post(2, "reuse", payload).status()).isEqualTo(201);
        var events = request(client, "GET", path + "/history", 1, null, null).body().path("events");
        assertThat(events)
                .extracting(event -> event.path("type").asText())
                .containsExactly("CREATED", "CANCELLED");
        assertThat(events.get(0).path("sequence").asLong())
                .isLessThan(events.get(1).path("sequence").asLong());
    }

    @Test
    void allowsAdjacencyAndCanonicalOffsetReplay() throws Exception {
        var booked = post(1, "offset", body(1, "09:00", "10:00"));
        var replay =
                post(
                        1,
                        "offset",
                        """
                {"equipmentId":1,"startsAt":"2030-04-08T03:30:00Z","endsAt":"2030-04-08T04:30:00Z"}
                """);
        assertThat(booked.status()).isEqualTo(201);
        assertThat(replay.status()).isEqualTo(200);
        assertThat(replay.body()).isEqualTo(booked.body());
        assertThat(post(2, "adjacent", body(1, "10:00", "11:00")).status()).isEqualTo(201);
    }

    @Test
    void maintenanceBlocksBookingsAndABookingBlocksDirectMaintenance() throws Exception {
        assertThat(post(1, "maintenance", body(2, "11:30", "12:00")).status()).isEqualTo(409);
        assertThat(post(1, "maintenance", body(2, "13:00", "13:15")).status()).isEqualTo(201);
        assertThatThrownBy(
                        () ->
                                db.sql(
                                                """
                INSERT INTO lab_slot (id, equipment_id, kind, starts_at, ends_at, created_at, reason)
                VALUES (?, 2, 'MAINTENANCE', ?, ?, now(), 'Probe check')
                """)
                                        .params(
                                                UUID.randomUUID(),
                                                OffsetDateTime.parse("2030-04-08T13:00+05:30"),
                                                OffsetDateTime.parse("2030-04-08T13:30+05:30"))
                                        .update())
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("no_active_equipment_overlap");
    }

    @Test
    void rollbackLetsLosingClientResubmitSameKeyAfterRelease() throws Exception {
        var payload = body(1, "09:00", "10:00");
        var winner = post(1, "winner", payload);
        assertThat(post(2, "loser", payload).status()).isEqualTo(409);
        assertThat(count("booking_request", "request_key = 'loser'")).isZero();
        var path = winner.headers().firstValue("Location").orElseThrow();
        request(client, "DELETE", path, 1, null, null);
        assertThat(post(2, "loser", payload).status()).isEqualTo(201);
    }

    @Test
    void rejectsBadInputAndMissingEquipmentWithProblemDetails() throws Exception {
        assertThat(
                        post(
                                        1,
                                        "bad",
                                        """
                {"equipmentId":1,"startsAt":"2030-04-08T18:15Z","endsAt":"2030-04-08T18:45Z"}
                """)
                                .body()
                                .path("detail")
                                .asText())
                .contains("same lab day");
        assertThat(
                        post(
                                        1,
                                        "bad",
                                        """
                {"equipmentId":1,"startsAt":"2030-04-08T09:00","endsAt":"2030-04-08T10:00"}
                """)
                                .status())
                .isEqualTo(400);
        assertThat(post(1, "bad", body(4, "10:00", "11:15")).body().path("detail").asText())
                .contains("OSC-02");
        var missing = post(1, "bad", body(999, "09:00", "09:30"));
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.body().path("code").asText()).isEqualTo("equipment-not-found");
        assertThat(post(1, "bad", body(4, "10:00", "11:00")).status()).isEqualTo(201);
    }

    private List<Reply> race(
            long firstBorrower,
            String firstKey,
            String firstBody,
            long secondBorrower,
            String secondKey,
            String secondBody)
            throws Exception {
        var barrier = new CyclicBarrier(2);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var first = workers.submit(competitor(barrier, firstBorrower, firstKey, firstBody));
            var second = workers.submit(competitor(barrier, secondBorrower, secondKey, secondBody));
            return List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS));
        }
    }

    private Callable<Reply> competitor(
            CyclicBarrier barrier, long borrower, String key, String payload) {
        return () -> {
            try (var independentClient =
                    HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()) {
                barrier.await(10, TimeUnit.SECONDS);
                return request(independentClient, "POST", "/api/bookings", borrower, key, payload);
            }
        };
    }

    private Reply post(long borrower, String key, String payload) throws Exception {
        return request(client, "POST", "/api/bookings", borrower, key, payload);
    }

    private Reply request(
            HttpClient connection,
            String method,
            String path,
            long borrower,
            String key,
            String body)
            throws Exception {
        var builder =
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                        .timeout(Duration.ofSeconds(15))
                        .header("X-Borrower-Id", Long.toString(borrower));
        if (key != null) {
            builder.header("Idempotency-Key", key);
        }
        if (body != null) {
            builder.header("Content-Type", "application/json");
        }
        var response =
                connection.send(
                        builder.method(
                                        method,
                                        body == null
                                                ? HttpRequest.BodyPublishers.noBody()
                                                : HttpRequest.BodyPublishers.ofString(body))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.headers(), json.readTree(response.body()));
    }

    private int count(String table, String predicate) {
        return db.sql("SELECT count(*) FROM " + table + " WHERE " + predicate)
                .query(Integer.class)
                .single();
    }

    private static String body(long equipment, String start, String end) {
        return """
                {"equipmentId":%d,"startsAt":"2030-04-08T%s:00+05:30","endsAt":"2030-04-08T%s:00+05:30"}
                """
                .formatted(equipment, start, end);
    }

    record Reply(int status, java.net.http.HttpHeaders headers, JsonNode body) {}
}
