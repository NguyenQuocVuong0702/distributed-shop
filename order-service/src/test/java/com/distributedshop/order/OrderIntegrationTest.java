package com.distributedshop.order;

import static org.assertj.core.api.Assertions.*;
import com.distributedshop.order.config.LocalTransactions;
import com.distributedshop.order.repository.OrderRepository;
import com.distributedshop.order.security.TokenRegistry;
import com.distributedshop.order.service.OrderWorker;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"ORDER_ACCEPT_NEW_ORDERS=true", "order.worker.enabled=false"})
class OrderIntegrationTest {
    static final String CUSTOMER = LivePeersFixture.randomToken(), CUSTOMER_B = LivePeersFixture.randomToken();
    static final LivePeersFixture PEERS = new LivePeersFixture();
    @Container static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4.13.1")
            .withDatabaseName("order_db").withUsername("order_user").withPassword(UUID.randomUUID().toString())
            .withTmpFs(Map.of("/var/lib/mysql", "rw"))
            .withCommand("--default-time-zone=+00:00", "--character-set-server=utf8mb4").withStartupTimeout(Duration.ofMinutes(3));
    static String jdbcUrl() { return MYSQL.getJdbcUrl() + (MYSQL.getJdbcUrl().contains("?") ? "&" : "?") + "connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true&connectTimeout=1000&socketTimeout=3000"; }
    static String digest(String token) { return HexFormat.of().formatHex(TokenRegistry.sha256(token)); }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", OrderIntegrationTest::jdbcUrl);
        r.add("spring.datasource.username", MYSQL::getUsername); r.add("spring.datasource.password", MYSQL::getPassword);
        r.add("spring.datasource.hikari.connection-init-sql", () -> "SET SESSION innodb_lock_wait_timeout=2");
        r.add("PRODUCT_SERVICE_URL", PEERS::productUrl); r.add("INVENTORY_SERVICE_URL", PEERS::inventoryUrl); r.add("PAYMENT_SERVICE_URL", PEERS::paymentUrl);
        r.add("ORDER_TO_PRODUCT_TOKEN", () -> PEERS.productToken); r.add("ORDER_TO_INVENTORY_TOKEN", () -> PEERS.inventoryToken); r.add("ORDER_TO_PAYMENT_TOKEN", () -> PEERS.paymentToken);
        r.add("DEMO_CUSTOMER_A_TOKEN_SHA256", () -> digest(CUSTOMER)); r.add("DEMO_CUSTOMER_B_TOKEN_SHA256", () -> digest(CUSTOMER_B));
        r.add("PAYMENT_TO_ORDER_TOKEN_SHA256", () -> digest(PEERS.callbackToken));
    }
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired JsonMapper mapper;
    @Autowired OrderWorker worker;
    @Autowired OrderRepository repository;
    @Autowired LocalTransactions transactions;
    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    record Reply(int status, String body, HttpHeaders headers) { }
    @BeforeEach void setup() {
        assertThat(MYSQL.getMappedPort(3306)).isNotEqualTo(3306);
        for (String table : List.of("payment_inbox", "api_idempotency", "order_actions", "order_progress", "order_items", "orders")) jdbc.update("DELETE FROM " + table);
        PEERS.reset(); PEERS.orderUrl = "http://127.0.0.1:" + port;
    }
    @AfterEach void cleanup() {
        PEERS.cleanupOrders(jdbc.queryForList("SELECT order_id FROM orders", String.class));
    }
    @AfterAll static void closeFixture() { PEERS.close(); }
    String key() { return "order-test-" + UUID.randomUUID(); }
    String body(String sku, int quantity, String scenario) {
        return "{\"items\":[{\"productId\":\"" + sku + "\",\"quantity\":" + quantity + "}],\"simulationScenario\":\"" + scenario + "\"}";
    }
    Reply call(String method, String path, String body, String key, String token, String correlation) throws Exception {
        return callAt("http://127.0.0.1:" + port, method, path, body, key, token, correlation);
    }
    Reply callAt(String url, String method, String path, String body, String key, String token, String correlation) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url + path)).timeout(Duration.ofSeconds(20));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (key != null) request.header("Idempotency-Key", key);
        if (correlation != null) request.header("X-Correlation-ID", correlation);
        if (body != null) request.header("Content-Type", "application/json");
        var response = http.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        return new Reply(response.statusCode(), response.body(), response.headers());
    }
    Reply create(String body, String key) throws Exception { return call("POST", "/api/v1/orders", body, key, CUSTOMER, null); }
    Reply get(String id) throws Exception { return call("GET", "/api/v1/orders/" + id, null, null, CUSTOMER, null); }
    Reply cancel(String id, String key) throws Exception { return call("POST", "/api/v1/orders/" + id + "/cancellations", "{\"reason\":\"CUSTOMER_REQUESTED\"}", key, CUSTOMER, null); }
    JsonNode data(Reply reply) { return mapper.readTree(reply.body()).get("data"); }
    String createOrder(String sku, String scenario) throws Exception {
        Reply reply = create(body(sku, 2, scenario), key());
        assertThat(reply.status()).as(reply.body()).isEqualTo(202);
        return data(reply).get("orderId").asText();
    }
    String state(String id) throws Exception { return data(get(id)).get("status").asText(); }
    void error(Reply reply, int status, String code) {
        assertThat(reply.status()).as(reply.body()).isEqualTo(status);
        JsonNode error = mapper.readTree(reply.body()).get("error");
        assertThat(error.get("code").asText()).isEqualTo(code);
        assertThat(error.get("details").isArray()).isTrue();
        assertThat(error.get("timestamp").asText()).matches(".*\\.\\d{3}Z");
        assertThat(reply.body()).doesNotContain("SQLException", "jdbc:mysql", "stackTrace");
    }
    void due(String id) { jdbc.update("UPDATE order_progress SET next_attempt_at=DATE_SUB(UTC_TIMESTAMP(3),INTERVAL 1 SECOND) WHERE order_id=?", id); }
    void tick(String id) { due(id); worker.runOnce(); }
    void stock(int onHand, int reserved) {
        assertThat(PEERS.inventoryDb.queryForMap("SELECT on_hand_quantity,reserved_quantity FROM inventory_stock WHERE product_id=?", PEERS.sku))
                .containsEntry("on_hand_quantity", onHand).containsEntry("reserved_quantity", reserved);
    }
    @Test void createsSnapshotAndReservesThenConfirmsWithTestOnlyPayment() throws Exception {
        String key = key(), body = body(PEERS.sku, 2, "APPROVE");
        Reply accepted = create(body, key);
        assertThat(accepted.status()).as(accepted.body()).isEqualTo(202);
        String id = data(accepted).get("orderId").asText();
        assertThat(data(accepted).get("status").asText()).isEqualTo("PENDING");
        assertThat(data(accepted).get("totalAmount").asLong()).isEqualTo(2000);
        assertThat(accepted.headers().firstValue("Location")).contains("/api/v1/orders/" + id);
        PEERS.productDb.update("UPDATE products SET unit_price=1500,price_version=2 WHERE product_id=?", PEERS.sku);
        assertThat(create(body, key).body()).isEqualTo(accepted.body());
        assertThat(PEERS.quotes.get()).isEqualTo(1);
        tick(id); assertThat(state(id)).isEqualTo("PAYMENT_PENDING"); stock(10, 2);
        tick(id); assertThat(state(id)).isEqualTo("CONFIRMING");
        tick(id); assertThat(state(id)).isEqualTo("CONFIRMED"); stock(8, 0);
        assertThat(data(get(id)).get("totalAmount").asLong()).isEqualTo(2000);
        assertThat(PEERS.reserves.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM order_actions WHERE order_id=?", Integer.class, id)).isEqualTo(3);
        System.out.println("LIVE REST: Product quote=2000 VND, Inventory reserved=2 then confirmed=2; Payment is src/test double.");
    }
    @Test void rejectsInsufficientStockWithoutAttemptingPayment() throws Exception {
        String id = createOrder(PEERS.emptySku, "APPROVE"); tick(id);
        assertThat(state(id)).isEqualTo("REJECTED");
        assertThat(data(get(id)).get("failureCode").asText()).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(PEERS.payments).isEmpty(); stock(10, 0);
    }
    @Test void omittedScenarioDefaultsToApproveButExplicitNullIsInvalid() throws Exception {
        String body = "{\"items\":[{\"productId\":\""+PEERS.sku+"\",\"quantity\":1}]}";
        Reply accepted = create(body, key());
        assertThat(accepted.status()).as(accepted.body()).isEqualTo(202);
        String id = data(accepted).get("orderId").asText();
        assertThat(repository.find(id, false).orElseThrow().scenario().name()).isEqualTo("APPROVE");
        error(create(body.substring(0,body.length()-1)+",\"simulationScenario\":null}", key()), 400, "INVALID_JSON");
    }
    @Test void concurrentCreateAndReplayDoNotQuoteOrReserveTwice() throws Exception {
        String key = key(), body = body(PEERS.sku, 2, "APPROVE");
        List<Reply> replies = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            List<Future<Reply>> futures = new ArrayList<>();
            for (int i=0;i<8;i++) futures.add(executor.submit(() -> { start.await(); return create(body, key); }));
            start.countDown();
            for (Future<Reply> future : futures) {
                Reply reply = future.get(20, TimeUnit.SECONDS);
                if (reply.status() == 409) { error(reply, 409, "REQUEST_IN_PROGRESS"); assertThat(reply.headers().firstValue("Retry-After")).contains("1"); Thread.sleep(1000); reply = create(body, key); }
                assertThat(reply.status()).as(reply.body()).isEqualTo(202); replies.add(reply);
            }
        }
        assertThat(replies.stream().map(Reply::body).distinct().count()).isEqualTo(1);
        assertThat(PEERS.quotes.get()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isEqualTo(1);
        String id = data(replies.getFirst()).get("orderId").asText(); tick(id); tick(id);
        assertThat(PEERS.reserves.get()).isEqualTo(1); stock(10, 2);
        error(create(body(PEERS.sku, 3, "APPROVE"), key), 409, "IDEMPOTENCY_KEY_REUSED");
    }
    @Test void cancellationBeforeReserveCreatesFencesAndReplaysOriginal202() throws Exception {
        String id = createOrder(PEERS.sku, "APPROVE"), key = key();
        Reply accepted = cancel(id, key); assertThat(accepted.status()).isEqualTo(202);
        assertThat(state(id)).isEqualTo("COMPENSATING");
        tick(id); assertThat(state(id)).isEqualTo("CANCELLED"); stock(10, 0);
        assertThat(cancel(id, key).body()).isEqualTo(accepted.body());
        assertThat(cancel(id, key()).status()).isEqualTo(200);
        assertThat(PEERS.payments.get(id)).containsEntry("status", "CLOSED").containsEntry("closureRequested", true);
    }
    @Test void releasesStockButDoesNotCancelWhenPaymentIsUnavailable() throws Exception {
        String id = createOrder(PEERS.sku, "APPROVE"); tick(id); stock(10, 2);
        PEERS.paymentUnavailable = true;
        assertThat(cancel(id, key()).status()).isEqualTo(202);
        tick(id); stock(10, 0); assertThat(state(id)).isEqualTo("COMPENSATING");
        assertThat(jdbc.queryForObject("SELECT unresolved_since IS NOT NULL FROM order_progress WHERE order_id=?", Boolean.class, id)).isTrue();
        PEERS.paymentUnavailable = false; tick(id);
        assertThat(state(id)).isEqualTo("CANCELLED");
    }
    @Test void unknownPaymentAndLateSuccessRequireRefundBeforeCancelled() throws Exception {
        PEERS.paymentOutcome = "UNKNOWN";
        String id = createOrder(PEERS.sku, "APPROVE"); tick(id); tick(id);
        assertThat(state(id)).isEqualTo("PAYMENT_UNKNOWN");
        assertThat(cancel(id, key()).status()).isEqualTo(202); tick(id);
        assertThat(state(id)).isEqualTo("COMPENSATING"); stock(10, 0);
        PEERS.payments.get(id).put("status", "SUCCEEDED");
        tick(id); assertThat(state(id)).isEqualTo("CANCELLED");
        assertThat(PEERS.refunds.get()).isEqualTo(1); stock(10, 0);
    }
    @Test void declineUsesClosureAndReleaseBeforeCancelled() throws Exception {
        String id = createOrder(PEERS.sku, "DECLINE"); tick(id); tick(id);
        assertThat(state(id)).isEqualTo("COMPENSATING"); tick(id);
        assertThat(state(id)).isEqualTo("CANCELLED");
        assertThat(data(get(id)).get("failureCode").asText()).isEqualTo("SIMULATED_DECLINE"); stock(10, 0);
    }
    @Test void enforcesOwnershipAndRejectsClientPrices() throws Exception {
        String id = createOrder(PEERS.sku, "APPROVE");
        error(call("GET", "/api/v1/orders/"+id, null, null, CUSTOMER_B, null), 404, "ORDER_NOT_FOUND");
        error(call("POST", "/api/v1/orders/"+id+"/cancellations", "{\"reason\":\"CUSTOMER_REQUESTED\"}", key(), CUSTOMER_B, null), 404, "ORDER_NOT_FOUND");
        assertThat(data(call("GET", "/api/v1/orders", null, null, CUSTOMER_B, null)).size()).isZero();
        error(create(body(PEERS.sku, 1, "APPROVE").replace("\"items\"", "\"totalAmount\":1,\"items\""), key()), 400, "UNKNOWN_FIELD");
        error(create(body(PEERS.sku, 1, "APPROVE").replace("\"items\"", "\"customerId\":\"55555555-5555-4555-8555-555555555556\",\"items\""), key()), 400, "UNKNOWN_FIELD");
        error(call("GET", "/api/v1/orders", null, null, null, null), 401, "UNAUTHENTICATED");
        error(call("GET", "/internal/v1/orders/"+id+"/payment-context", null, null, CUSTOMER, null), 403, "FORBIDDEN");
        error(call("POST", "/internal/v1/orders/"+id+"/payment-context", "{}", key(), PEERS.callbackToken, null), 403, "FORBIDDEN");
        error(call("GET", "/api/v1/orders?size=101", null, null, CUSTOMER, null), 400, "VALIDATION_ERROR");
    }
    @Test void listFiltersAndSortsByCreatedAtThenId() throws Exception {
        String a = createOrder(PEERS.sku, "APPROVE"), b = createOrder(PEERS.emptySku, "APPROVE");
        tick(a); tick(b);
        Reply list = call("GET", "/api/v1/orders?page=0&size=1&status=REJECTED", null, null, CUSTOMER, null);
        assertThat(list.status()).isEqualTo(200);
        assertThat(data(list).size()).isEqualTo(1); assertThat(data(list).get(0).get("orderId").asText()).isEqualTo(b);
        assertThat(mapper.readTree(list.body()).get("meta").get("totalElements").asLong()).isEqualTo(1);
    }
    @Test void product503AndRecoveryRetrySameKeyBeforeAcceptance() throws Exception {
        String key = key(), body = body(PEERS.sku, 1, "APPROVE");
        PEERS.fault.set("PRODUCT_503"); error(create(body, key), 503, "DEPENDENCY_UNAVAILABLE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        PEERS.fault.set("NONE"); assertThat(create(body, key).status()).isEqualTo(202);
    }
    @ParameterizedTest @ValueSource(strings={"PRODUCT_TIMEOUT", "PRODUCT_BODY_TIMEOUT"})
    void productTimeoutIsNotAReceivedOrderAndCanRecover(String fault) throws Exception {
        String key = key(), body = body(PEERS.sku, 1, "APPROVE");
        PEERS.fault.set(fault); error(create(body, key), 503, "DEPENDENCY_UNAVAILABLE");
        PEERS.drain(); PEERS.fault.set("NONE");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM orders", Integer.class)).isZero();
        assertThat(create(body, key).status()).isEqualTo(202);
    }
    @Test void inventoryFailureRemainsReservingAndRecovers() throws Exception {
        String id = createOrder(PEERS.sku, "APPROVE"); PEERS.fault.set("INVENTORY_503"); tick(id);
        assertThat(state(id)).isEqualTo("RESERVING");
        PEERS.fault.set("NONE"); tick(id); assertThat(state(id)).isEqualTo("PAYMENT_PENDING"); stock(10, 2);
    }
    @Test void lostReserveResponseIsReconciledWithoutSecondHold() throws Exception {
        String id = createOrder(PEERS.sku, "APPROVE"); PEERS.fault.set("RESERVE_RESPONSE_LOST"); tick(id);
        assertThat(state(id)).isEqualTo("RESERVING"); stock(10, 2);
        PEERS.fault.set("NONE"); tick(id);
        assertThat(state(id)).isEqualTo("PAYMENT_PENDING"); stock(10, 2);
        assertThat(PEERS.reserves.get()).isEqualTo(1);
    }
    @Test void lostConfirmResponseKeepsConfirmingAndRejectsCancellation() throws Exception {
        String id = createOrder(PEERS.sku, "APPROVE"); tick(id); tick(id);
        PEERS.fault.set("CONFIRM_RESPONSE_LOST"); tick(id);
        assertThat(state(id)).isEqualTo("CONFIRMING"); stock(8, 0);
        error(cancel(id, key()), 409, "CANCELLATION_NOT_ALLOWED");
        PEERS.fault.set("NONE"); tick(id);
        assertThat(state(id)).isEqualTo("CONFIRMED"); assertThat(PEERS.confirms.get()).isEqualTo(1);
    }
    @Test void expiresReservationThenRefundsTestPaymentWithoutConfirming() throws Exception {
        PEERS.paymentOutcome = "UNKNOWN";
        String id = createOrder(PEERS.sku, "APPROVE"); tick(id); tick(id);
        PEERS.inventoryDb.update("UPDATE reservations SET expires_at=UTC_TIMESTAMP(3) WHERE order_id=?", id);
        tick(id); assertThat(state(id)).isEqualTo("COMPENSATING");
        tick(id); assertThat(state(id)).isEqualTo("COMPENSATING"); stock(10, 0);
        PEERS.payments.get(id).put("status", "SUCCEEDED"); tick(id);
        assertThat(state(id)).isEqualTo("CANCELLED"); assertThat(PEERS.confirms.get()).isZero(); assertThat(PEERS.refunds.get()).isEqualTo(1);
    }
    @Test void callbackInboxIsIdempotentAndNeverTreatsAnEventAsPaymentProof() throws Exception {
        PEERS.paymentOutcome = "UNKNOWN";
        String id = createOrder(PEERS.sku, "APPROVE"); tick(id); tick(id);
        var order = repository.find(id, false).orElseThrow();
        String eventId = UUID.randomUUID().toString();
        Map<String,Object> paymentData = new LinkedHashMap<>();
        paymentData.put("paymentId", PEERS.payments.get(id).get("paymentId")); paymentData.put("orderId", id);
        paymentData.put("reservationId", order.reservationId()); paymentData.put("status", "SUCCEEDED"); paymentData.put("amount", 2000);
        paymentData.put("currency", "VND"); paymentData.put("failureCode", null); paymentData.put("paymentVersion", 2);
        Map<String,Object> event = new LinkedHashMap<>();
        event.put("eventId", eventId); event.put("eventType", "PaymentSucceeded"); event.put("schemaVersion", 1);
        event.put("occurredAt", "2026-11-30T02:00:00.000Z"); event.put("correlationId", order.correlation()); event.put("data", paymentData);
        String body = mapper.writeValueAsString(event), key = key(), path = "/internal/v1/orders/"+id+"/payment-results";
        Reply accepted = call("POST", path, body, key, PEERS.callbackToken, order.correlation());
        assertThat(accepted.status()).as(accepted.body()).isEqualTo(202);
        assertThat(call("POST", path, body, key, PEERS.callbackToken, order.correlation()).body()).isEqualTo(accepted.body());
        tick(id); assertThat(state(id)).isEqualTo("PAYMENT_UNKNOWN"); assertThat(PEERS.confirms.get()).isZero();
        event.put("occurredAt", "2026-11-30T02:00:01.000Z");
        error(call("POST", path, mapper.writeValueAsString(event), key(), PEERS.callbackToken, order.correlation()), 409, "EVENT_PAYLOAD_MISMATCH");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM payment_inbox", Integer.class)).isEqualTo(1);
    }
    @Test void manualDeadlinePreservesResumeStateAndDoesNotResetUnresolvedTime() throws Exception {
        String id = createOrder(PEERS.sku, "APPROVE");
        var since = jdbc.queryForObject("SELECT unresolved_since FROM order_progress WHERE order_id=?", LocalDateTime.class, id);
        tick(id); PEERS.paymentUnavailable = true; tick(id);
        assertThat(state(id)).isEqualTo("PAYMENT_UNKNOWN");
        jdbc.update("UPDATE order_progress SET manual_review_at=UTC_TIMESTAMP(3) WHERE order_id=?", id); tick(id);
        assertThat(state(id)).isEqualTo("MANUAL_REVIEW");
        assertThat(jdbc.queryForObject("SELECT resume_state FROM order_progress WHERE order_id=?", String.class, id)).isEqualTo("PAYMENT_UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT unresolved_since FROM order_progress WHERE order_id=?", LocalDateTime.class, id)).isEqualTo(since);
        PEERS.paymentUnavailable = false; tick(id); assertThat(state(id)).isEqualTo("MANUAL_REVIEW");
    }
    @Test void cancellationWinsBeforeLateSucceededObservationCanStartConfirm() throws Exception {
        String id = createOrder(PEERS.sku, "APPROVE"); tick(id);
        PEERS.succeededPayment(id, repository.find(id, false).orElseThrow().reservationId(), 2000);
        PEERS.paymentReadEntered = new CountDownLatch(1); PEERS.paymentReadRelease = new CountDownLatch(1);
        CompletableFuture<Void> running = CompletableFuture.runAsync(worker::runOnce);
        try {
            assertThat(PEERS.paymentReadEntered.await(3, TimeUnit.SECONDS)).isTrue();
            assertThat(cancel(id, key()).status()).isEqualTo(202);
        } finally { PEERS.paymentReadRelease.countDown(); }
        running.get(10, TimeUnit.SECONDS);
        PEERS.paymentReadEntered = null; PEERS.paymentReadRelease = null;
        assertThat(state(id)).isEqualTo("COMPENSATING"); assertThat(PEERS.confirms.get()).isZero();
        tick(id); assertThat(state(id)).isEqualTo("CANCELLED"); assertThat(PEERS.refunds.get()).isEqualTo(1); stock(10, 0);
    }
    @Test void newApplicationRecoversPersistedIntentAndExpiredLeaseWithCreateGateClosed() throws Exception {
        String id = createOrder(PEERS.sku, "APPROVE");
        transactions.run(() -> {
            var header = repository.find(id, true).orElseThrow();
            repository.change(header, com.distributedshop.order.service.OrderState.RESERVING, null, null, false, null);
            repository.ensureAction(id, "RESERVE", "/internal/v1/inventory/reservations", mapper.writeValueAsString(Map.of("orderId", id, "items", List.of(new com.distributedshop.order.dto.OrderRequests.Item(PEERS.sku, 2)))));
            repository.lease(id, UUID.randomUUID().toString(), repository.now().minusSeconds(1));
            return null;
        });
        Map<String,Object> values = new HashMap<>();
        values.put("server.port", 0); values.put("spring.datasource.url", jdbcUrl()); values.put("spring.datasource.username", MYSQL.getUsername()); values.put("spring.datasource.password", MYSQL.getPassword());
        values.put("order.worker.enabled", false); values.put("ORDER_ACCEPT_NEW_ORDERS", false);
        values.put("PRODUCT_SERVICE_URL", PEERS.productUrl()); values.put("INVENTORY_SERVICE_URL", PEERS.inventoryUrl()); values.put("PAYMENT_SERVICE_URL", PEERS.paymentUrl());
        values.put("ORDER_TO_PRODUCT_TOKEN", PEERS.productToken); values.put("ORDER_TO_INVENTORY_TOKEN", PEERS.inventoryToken); values.put("ORDER_TO_PAYMENT_TOKEN", PEERS.paymentToken);
        values.put("DEMO_CUSTOMER_A_TOKEN_SHA256", digest(CUSTOMER)); values.put("DEMO_CUSTOMER_B_TOKEN_SHA256", digest(CUSTOMER_B)); values.put("PAYMENT_TO_ORDER_TOKEN_SHA256", digest(PEERS.callbackToken));
        var environment = new StandardEnvironment(); environment.getPropertySources().addFirst(new MapPropertySource("isolatedRestart", values));
        try (var restarted = new SpringApplicationBuilder(OrderApplication.class).environment(environment).run()) {
            String url = "http://127.0.0.1:" + restarted.getEnvironment().getProperty("local.server.port");
            PEERS.orderUrl = url;
            error(callAt(url, "POST", "/api/v1/orders", body(PEERS.sku, 1, "APPROVE"), key(), CUSTOMER, null), 503, "SERVICE_UNAVAILABLE");
            restarted.getBean(OrderWorker.class).runOnce();
            assertThat(data(callAt(url, "GET", "/api/v1/orders/"+id, null, null, CUSTOMER, null)).get("status").asText()).isEqualTo("PAYMENT_PENDING");
            stock(10, 2);
            restarted.getBean(OrderWorker.class).runOnce(); restarted.getBean(OrderWorker.class).runOnce();
            assertThat(state(id)).isEqualTo("CONFIRMED"); stock(8, 0);
        } finally { PEERS.orderUrl = "http://127.0.0.1:" + port; }
    }
}
