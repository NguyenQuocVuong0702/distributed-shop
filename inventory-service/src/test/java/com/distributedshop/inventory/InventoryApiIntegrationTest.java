package com.distributedshop.inventory;

import static org.assertj.core.api.Assertions.*;
import com.distributedshop.inventory.security.TokenRegistry;
import com.distributedshop.inventory.service.InventoryService;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "inventory.expiry.enabled=false")
class InventoryApiIntegrationTest {
    static final String BASE = "/internal/v1/inventory";
    static final String FIRST = "22222222-2222-4222-8222-222222222222";
    static final String SECOND = "22222222-2222-4222-8222-222222222223";
    static final String EMPTY = "22222222-2222-4222-8222-222222222225";
    static final String TOKEN = UUID.randomUUID() + "-" + UUID.randomUUID();
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.13.1")
            .withDatabaseName("inventory_db").withUsername("inventory_user").withPassword(UUID.randomUUID().toString())
            .withTmpFs(Map.of("/var/lib/mysql", "rw"))
            .withCommand("--default-time-zone=+00:00", "--character-set-server=utf8mb4")
            .withStartupTimeout(Duration.ofMinutes(3));
    @DynamicPropertySource static void configuration(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", () -> MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?")
                + "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=1000&socketTimeout=3000");
        r.add("spring.datasource.username", MYSQL::getUsername);
        r.add("spring.datasource.password", MYSQL::getPassword);
        r.add("spring.datasource.hikari.connection-init-sql", () -> "SET SESSION innodb_lock_wait_timeout=2");
        r.add("ORDER_TO_INVENTORY_TOKEN_SHA256", () -> HexFormat.of().formatHex(TokenRegistry.sha256(TOKEN)));
    }
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper mapper;
    @Autowired InventoryService service;
    @Autowired Flyway flyway;
    final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    record Reply(int status, String body, HttpHeaders headers) { }
    @BeforeEach void isolate() {
        assertThat(MYSQL.getMappedPort(3306)).isNotEqualTo(3306);
        assertThat(jdbc.queryForObject("SELECT DATABASE()", String.class)).isEqualTo("inventory_db");
        for (String table : List.of("idempotency_records", "reservation_items", "reservations", "inventory_orders", "inventory_stock")) {
            jdbc.update("DELETE FROM " + table);
        }
        var seed = new ResourceDatabasePopulator(new ClassPathResource("db/migration/V2__seed_inventory.sql"));
        seed.execute(Objects.requireNonNull(jdbc.getDataSource()));
    }
    String key() { return "test-" + UUID.randomUUID(); }
    String order() { return UUID.randomUUID().toString(); }
    String item(String id, int quantity) { return "{\"productId\":\"" + id + "\",\"quantity\":" + quantity + "}"; }
    String reserveBody(String order, String items) { return "{\"orderId\":\"" + order + "\",\"items\":[" + items + "]}"; }
    Reply call(String method, String path, String body, String key, String token, String correlation) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + BASE + path)).timeout(Duration.ofSeconds(30));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (key != null) request.header("Idempotency-Key", key);
        if (correlation != null) request.header("X-Correlation-ID", correlation);
        if (body != null) request.header("Content-Type", "application/json");
        var response = client.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.body(), response.headers());
    }
    Reply post(String path, String body, String key) throws Exception { return call("POST", path, body, key, TOKEN, null); }
    Reply get(String path) throws Exception { return call("GET", path, null, null, TOKEN, null); }
    @SuppressWarnings("unchecked") Map<String,Object> data(Reply r) { return (Map<String,Object>)mapper.readValue(r.body(), Map.class).get("data"); }
    void error(Reply r, int status, String code) {
        assertThat(r.status()).as(r.body()).isEqualTo(status);
        var json = mapper.readTree(r.body()).get("error");
        assertThat(json.get("code").asText()).isEqualTo(code);
        assertThat(json.get("details").isArray()).isTrue();
        assertThat(json.get("timestamp").asText()).matches(".*\\.\\d{3}Z");
        assertThat(r.body()).doesNotContain("SQLException", "stackTrace", "jdbc:mysql");
    }
    String reserve(String order, int quantity) throws Exception {
        var reply = post("/reservations", reserveBody(order, item(FIRST, quantity)), key());
        assertThat(reply.status()).as(reply.body()).isEqualTo(201);
        return data(reply).get("reservationId").toString();
    }
    Reply confirm(String id, String order, String key) throws Exception { return post("/reservations/" + id + "/confirm", "{\"orderId\":\"" + order + "\"}", key); }
    Reply release(String order, String key) throws Exception { return post("/reservations/by-order/" + order + "/release", "{\"reason\":\"ORDER_COMPENSATION\"}", key); }
    void stock(int onHand, int reserved) {
        assertThat(jdbc.queryForMap("SELECT on_hand_quantity,reserved_quantity FROM inventory_stock WHERE product_id=?", FIRST))
                .containsEntry("on_hand_quantity", onHand).containsEntry("reserved_quantity", reserved);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inventory_stock WHERE on_hand_quantity<0 OR reserved_quantity<0 OR reserved_quantity>on_hand_quantity", Integer.class)).isZero();
    }
    @Test void seedAvailabilityAndMissingSku() throws Exception {
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inventory_stock", Integer.class)).isEqualTo(5);
        var reply = post("/availability", "{\"items\":[" + item(FIRST, 1) + "," + item(EMPTY, 1) + "]}", null);
        assertThat(reply.status()).isEqualTo(200);
        assertThat(reply.body()).contains("\"availableQuantity\":10", "\"sufficient\":false");
        error(post("/availability", "{\"items\":[" + item(order(), 1) + "]}", null), 404, "INVENTORY_NOT_FOUND");
        stock(10, 0);
    }
    @Test void reserveConfirmAndAuditedReturnAreIdempotent() throws Exception {
        String order = order(), reserveKey = key(), body = reserveBody(order, item(FIRST, 2));
        Reply initial = post("/reservations", body, reserveKey);
        assertThat(initial.status()).isEqualTo(201);
        String id = data(initial).get("reservationId").toString();
        assertThat(initial.headers().firstValue("Location")).contains(BASE + "/reservations/" + id);
        Reply replay = post("/reservations", body, reserveKey);
        assertThat(replay.body()).isEqualTo(initial.body());
        assertThat(replay.headers().firstValue("Idempotency-Replayed")).contains("true");
        assertThat(post("/reservations", body, key()).status()).isEqualTo(200);
        stock(10, 2);
        String confirmKey = key();
        Reply confirmed = confirm(id, order, confirmKey);
        assertThat(data(confirmed).get("status")).isEqualTo("CONFIRMED");
        assertThat(confirm(id, order, confirmKey).body()).isEqualTo(confirmed.body());
        assertThat(confirm(id, order, key()).status()).isEqualTo(200);
        stock(8, 0);
        error(release(order, key()), 409, "RESERVATION_STATE_CONFLICT");
        String returnBody = "{\"orderId\":\"" + order + "\",\"reason\":\"ORDER_COMPENSATION\"}", returnKey = key();
        Reply returned = post("/reservations/" + id + "/returns", returnBody, returnKey);
        assertThat(data(returned).get("status")).isEqualTo("RETURNED");
        assertThat(post("/reservations/" + id + "/returns", returnBody, returnKey).body()).isEqualTo(returned.body());
        assertThat(post("/reservations/" + id + "/returns", returnBody, key()).status()).isEqualTo(200);
        assertThat(confirm(id, order, confirmKey).body()).isEqualTo(confirmed.body());
        assertThat(data(get("/reservations/" + id)).get("status")).isEqualTo("RETURNED");
        stock(10, 0);
    }
    @Test void rejectionIsDurableAndBatchDoesNotPartiallyReserve() throws Exception {
        String order = order(), key = key(), body = reserveBody(order, item(FIRST, 1) + "," + item(EMPTY, 1));
        Reply rejected = post("/reservations", body, key);
        error(rejected, 409, "INSUFFICIENT_STOCK");
        var view = data(get("/reservations/by-order/" + order));
        assertThat(view).containsEntry("status", "REJECTED").containsEntry("expiresAt", null).containsEntry("failureCode", "INSUFFICIENT_STOCK");
        assertThat(rejected.body()).contains(view.get("reservationId").toString());
        jdbc.update("UPDATE inventory_stock SET on_hand_quantity=20 WHERE product_id=?", EMPTY);
        assertThat(post("/reservations", body, key).body()).isEqualTo(rejected.body());
        error(post("/reservations", body, key()), 409, "INSUFFICIENT_STOCK");
        stock(10, 0);
        String missingOrder = order();
        error(post("/reservations", reserveBody(missingOrder, item(FIRST, 1) + "," + item(order(), 1)), key()), 404, "INVENTORY_NOT_FOUND");
        error(get("/reservations/by-order/" + missingOrder), 404, "RESERVATION_NOT_FOUND");
        stock(10, 0);
    }
    @Test void releaseReplayAndTombstonePreventLateReserve() throws Exception {
        String order = order(), id = reserve(order, 3), key = key();
        Reply released = release(order, key);
        assertThat(data(released).get("status")).isEqualTo("RELEASED");
        assertThat(release(order, key).body()).isEqualTo(released.body());
        assertThat(release(order, key()).status()).isEqualTo(200);
        error(confirm(id, order, key()), 409, "RESERVATION_STATE_CONFLICT");
        String absent = order();
        var tombstone = data(release(absent, key()));
        assertThat(tombstone).containsEntry("status", "RELEASED").containsEntry("expiresAt", null);
        assertThat((List<?>)tombstone.get("items")).isEmpty();
        error(post("/reservations", reserveBody(absent, item(FIRST, 1)), key()), 409, "RESERVATION_CLOSED");
        stock(10, 0);
    }
    @Test void canonicalPayloadReplayAndBusinessConflict() throws Exception {
        String order = order(), key = key();
        String body = reserveBody(order, item(FIRST, 1) + "," + item(SECOND, 2));
        Reply original = post("/reservations", body, key);
        assertThat(post("/reservations", reserveBody(order, item(SECOND, 2) + "," + item(FIRST, 1)), key).body()).isEqualTo(original.body());
        error(post("/reservations", reserveBody(order, item(FIRST, 2)), key), 409, "IDEMPOTENCY_KEY_REUSED");
        error(post("/reservations", reserveBody(order, item(FIRST, 2)), key()), 409, "BUSINESS_KEY_CONFLICT");
        error(confirm(data(original).get("reservationId").toString(), order(), key()), 422, "RESERVATION_MISMATCH");
        stock(10, 1);
    }
    @Test void validatesInputHeadersAndServerOwnedFields() throws Exception {
        error(post("/reservations", reserveBody(order(), item(FIRST, 0)), key()), 400, "VALIDATION_ERROR");
        error(post("/reservations", reserveBody(order(), item(FIRST, 1) + "," + item(FIRST, 1)), key()), 400, "VALIDATION_ERROR");
        error(post("/reservations", reserveBody(order(), item(FIRST, 1)), null), 400, "IDEMPOTENCY_KEY_REQUIRED");
        error(post("/reservations", reserveBody(order(), item(FIRST, 1)), "short"), 400, "INVALID_HEADER");
        error(post("/reservations", reserveBody(order(), item(FIRST, 1)).replace("\"items\"", "\"expiresAt\":null,\"items\""), key()), 400, "UNKNOWN_FIELD");
        error(post("/availability", "{\"items\":[{\"productId\":\"" + FIRST + "\",\"quantity\":1.5}]}", null), 400, "INVALID_JSON");
        error(get("/reservations/bad"), 400, "INVALID_ID");
        stock(10, 0);
    }
    @Test void authenticatesBeforeReplayAndPropagatesCorrelation() throws Exception {
        String body = "{\"items\":[" + item(FIRST, 1) + "]}";
        error(call("POST", "/availability", body, null, null, null), 401, "UNAUTHENTICATED");
        error(call("POST", "/availability", body, null, "customer-or-wrong-token", null), 401, "UNAUTHENTICATED");
        error(call("GET", "/forbidden", null, null, TOKEN, null), 403, "FORBIDDEN");
        String correlation = order();
        assertThat(call("POST", "/availability", body, null, TOKEN, correlation).headers().firstValue("X-Correlation-ID")).contains(correlation);
        error(call("POST", "/availability", body, null, TOKEN, "bad"), 400, "INVALID_HEADER");
        String order = order(), key = key(), reserve = reserveBody(order, item(FIRST, 1));
        assertThat(post("/reservations", reserve, key).status()).isEqualTo(201);
        error(call("POST", "/reservations", reserve, key, null, null), 401, "UNAUTHENTICATED");
    }
    @Test void expiryAtDeadlineIsDurableAndOldReplayStaysOld() throws Exception {
        String order = order(), key = key(), body = reserveBody(order, item(FIRST, 2));
        Reply active = post("/reservations", body, key);
        String id = data(active).get("reservationId").toString();
        jdbc.update("UPDATE reservations SET expires_at=UTC_TIMESTAMP(3) WHERE reservation_id=?", id);
        error(confirm(id, order, key()), 409, "RESERVATION_EXPIRED");
        assertThat(data(get("/reservations/" + id))).containsEntry("status", "EXPIRED").containsEntry("version", 2);
        assertThat(post("/reservations", body, key).body()).isEqualTo(active.body());
        error(post("/reservations", body, key()), 409, "RESERVATION_CLOSED");
        assertThat(release(order, key()).status()).isEqualTo(200);
        stock(10, 0);
        String queried = order(), queriedId = reserve(queried, 1);
        jdbc.update("UPDATE reservations SET expires_at=UTC_TIMESTAMP(3) WHERE reservation_id=?", queriedId);
        assertThat(data(get("/reservations/by-order/" + queried)).get("status")).isEqualTo("EXPIRED");
        stock(10, 0);
    }
    @Test void workerRecoversOverdueReservationsAndMigrationsDoNotReset() throws Exception {
        String order = order(), id = reserve(order, 1);
        jdbc.update("UPDATE reservations SET expires_at=UTC_TIMESTAMP(3) WHERE reservation_id=?", id);
        service.expireDue();
        service.expireDue();
        stock(10, 0);
        assertThat(jdbc.queryForObject("SELECT status FROM reservations WHERE reservation_id=?", String.class, id)).isEqualTo("EXPIRED");
        jdbc.update("UPDATE inventory_stock SET on_hand_quantity=9 WHERE product_id=?", FIRST);
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        stock(9, 0);
    }
    List<Reply> concurrent(int count, java.util.function.IntFunction<Reply> request) throws Exception {
        var start = new CountDownLatch(1);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Reply>> futures = new ArrayList<>();
            for (int i = 0; i < count; i++) { int index = i; futures.add(executor.submit(() -> { start.await(); return request.apply(index); })); }
            start.countDown();
            List<Reply> result = new ArrayList<>();
            for (Future<Reply> future : futures) result.add(future.get(45, TimeUnit.SECONDS));
            return result;
        }
    }
    @Test void oneHundredIndependentRequestsReserveOnlyTenUnits() throws Exception {
        long start = System.nanoTime();
        var results = concurrent(100, i -> {
            try { return post("/reservations", reserveBody(order(), item(FIRST, 1)), key()); }
            catch (Exception e) { throw new CompletionException(e); }
        });
        assertThat(results.stream().filter(r -> r.status() == 201).count()).isEqualTo(10);
        assertThat(results.stream().filter(r -> r.status() == 409 && r.body().contains("INSUFFICIENT_STOCK")).count()).isEqualTo(90);
        stock(10, 10);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservations WHERE status='ACTIVE'", Integer.class)).isEqualTo(10);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservations WHERE status='REJECTED'", Integer.class)).isEqualTo(90);
        System.out.printf("CONCURRENCY: requests=100 active=10 rejected=90 onHand=10 reserved=10 available=0 elapsedMs=%d%n", (System.nanoTime()-start)/1_000_000);
    }
    @Test void concurrentSameKeyCreatesExactlyOneReservation() throws Exception {
        String order = order(), key = key(), body = reserveBody(order, item(FIRST, 1));
        var replies = concurrent(12, i -> {
            try {
                Reply reply = post("/reservations", body, key);
                for (int attempt = 0; reply.status() == 409 && reply.body().contains("REQUEST_IN_PROGRESS") && attempt < 3; attempt++) {
                    assertThat(reply.headers().firstValue("Retry-After")).contains("1");
                    Thread.sleep(1000L << attempt);
                    reply = post("/reservations", body, key);
                }
                return reply;
            } catch (Exception e) { throw new CompletionException(e); }
        });
        assertThat(replies).allSatisfy(r -> assertThat(r.status()).as(r.body()).isEqualTo(201));
        assertThat(replies.stream().map(Reply::body).distinct().count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reservations", Integer.class)).isEqualTo(1);
        stock(10, 1);
    }
    @Test void confirmReleaseRaceHasOneWinnerAndNoDoubleMutation() throws Exception {
        String order = order(), id = reserve(order, 1);
        var replies = concurrent(2, i -> {
            try { return i == 0 ? confirm(id, order, key()) : release(order, key()); }
            catch (Exception e) { throw new CompletionException(e); }
        });
        assertThat(replies.stream().map(Reply::status).toList()).containsExactlyInAnyOrder(200, 409);
        String status = data(get("/reservations/" + id)).get("status").toString();
        assertThat(status).isIn("CONFIRMED", "RELEASED");
        stock(status.equals("CONFIRMED") ? 9 : 10, 0);
    }
    @Test void reserveReleaseRaceAndConfirmExpireRaceKeepFences() throws Exception {
        String order = order();
        concurrent(2, i -> { try { return i == 0 ? post("/reservations", reserveBody(order, item(FIRST, 1)), key()) : release(order, key()); }
            catch (Exception e) { throw new CompletionException(e); } });
        assertThat(data(get("/reservations/by-order/" + order)).get("status")).isEqualTo("RELEASED");
        stock(10, 0);
        String expiring = order(), id = reserve(expiring, 1);
        jdbc.update("UPDATE reservations SET expires_at=UTC_TIMESTAMP(3) WHERE reservation_id=?", id);
        concurrent(2, i -> { try { if (i == 0) return confirm(id, expiring, key()); service.expireDue(); return get("/reservations/"+id); }
            catch (Exception e) { throw new CompletionException(e); } });
        assertThat(data(get("/reservations/" + id)).get("status")).isEqualTo("EXPIRED");
        stock(10, 0);
    }
}
