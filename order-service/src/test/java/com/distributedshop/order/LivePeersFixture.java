package com.distributedshop.order;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

/** Test harness only: real Product/Inventory over fault-injecting proxies; Payment is a test double. */
final class LivePeersFixture implements AutoCloseable {
    final String sku = UUID.randomUUID().toString(), emptySku = UUID.randomUUID().toString();
    final String paymentToken = randomToken(), callbackToken = randomToken();
    final String productToken = required("TEST_ORDER_TO_PRODUCT_TOKEN"), inventoryToken = required("TEST_ORDER_TO_INVENTORY_TOKEN");
    final JdbcTemplate productDb = database("product", required("TEST_PRODUCT_DB_PASSWORD"));
    final JdbcTemplate inventoryDb = database("inventory", required("TEST_INVENTORY_DB_PASSWORD"));
    final JsonMapper mapper = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
    final ExecutorService executor = Executors.newCachedThreadPool();
    final HttpServer productProxy, inventoryProxy, paymentDouble;
    final AtomicReference<String> fault = new AtomicReference<>("NONE");
    final AtomicInteger active = new AtomicInteger(), quotes = new AtomicInteger(), reserves = new AtomicInteger(), confirms = new AtomicInteger(), refunds = new AtomicInteger();
    final Map<String,Map<String,Object>> payments = new ConcurrentHashMap<>();
    volatile String paymentOutcome = "SUCCEEDED", orderUrl;
    volatile boolean paymentUnavailable;
    volatile CountDownLatch paymentReadEntered, paymentReadRelease;
    private final List<String> productSeed, inventorySeed;
    private final String seedFilter = "product_id IN ('22222222-2222-4222-8222-222222222222','22222222-2222-4222-8222-222222222223','22222222-2222-4222-8222-222222222224','22222222-2222-4222-8222-222222222225','22222222-2222-4222-8222-222222222226')";
    LivePeersFixture() {
        productSeed = productSeed(); inventorySeed = inventorySeed();
        if (productSeed.size() != 5 || inventorySeed.size() != 5) throw new IllegalStateException("Real demo peers must have five seed rows before testing.");
        for (String id : List.of(sku, emptySku)) {
            productDb.update("INSERT INTO products(product_id,name,unit_price,currency,status,price_version,updated_at) VALUES (?,'Order isolated test fixture',1000,'VND','ACTIVE',1,UTC_TIMESTAMP(3))", id);
            inventoryDb.update("INSERT INTO inventory_stock(product_id,on_hand_quantity,reserved_quantity,version) VALUES (?,?,0,1)", id, id.equals(sku) ? 10 : 0);
        }
        productProxy = server(exchange -> proxy(exchange, true));
        inventoryProxy = server(exchange -> proxy(exchange, false));
        paymentDouble = server(this::payment);
    }
    String productUrl() { return url(productProxy); }
    String inventoryUrl() { return url(inventoryProxy); }
    String paymentUrl() { return url(paymentDouble); }
    void reset() {
        drain(); fault.set("NONE"); quotes.set(0); reserves.set(0); confirms.set(0); refunds.set(0);
        payments.clear(); paymentOutcome = "SUCCEEDED"; paymentUnavailable = false;
        paymentReadEntered = null; paymentReadRelease = null;
        inventoryDb.update("UPDATE inventory_stock SET on_hand_quantity=10,reserved_quantity=0,version=1 WHERE product_id=?", sku);
        productDb.update("UPDATE products SET unit_price=1000,price_version=1,status='ACTIVE' WHERE product_id IN (?,?)", sku, emptySku);
    }
    void cleanupOrders(List<String> ids) {
        drain(); fault.set("NONE");
        for (String order : ids) {
            try {
                String route = "/internal/v1/inventory/reservations/by-order/" + order + "/release";
                HttpResponse<String> release = direct(required("TEST_INVENTORY_URL"), inventoryToken, "POST", route,
                        "{\"reason\":\"ORDER_COMPENSATION\"}", "order-" + order + "-fixture-cleanup");
                if (release.statusCode() == 409) {
                    var current = direct(required("TEST_INVENTORY_URL"), inventoryToken, "GET", "/internal/v1/inventory/reservations/by-order/" + order, null, null);
                    var data = mapper.readTree(current.body()).get("data");
                    if (!data.get("status").asText().equals("CONFIRMED")) throw new IllegalStateException("Unexpected fixture reservation state.");
                    var returned = direct(required("TEST_INVENTORY_URL"), inventoryToken, "POST", "/internal/v1/inventory/reservations/" + data.get("reservationId").asText() + "/returns",
                            "{\"orderId\":\"" + order + "\",\"reason\":\"ORDER_COMPENSATION\"}", "order-" + order + "-fixture-return");
                    if (returned.statusCode() != 200) throw new IllegalStateException("Fixture return failed.");
                } else if (release.statusCode() != 200) throw new IllegalStateException("Fixture release failed.");
            } catch (Exception e) { throw new IllegalStateException("Could not safely close temporary Inventory reservations; fixture retained.", e); }
            inventoryDb.update("DELETE FROM idempotency_records WHERE caller_principal='service:order' AND idempotency_key LIKE ?", "order-" + order + "-%");
            inventoryDb.update("DELETE ri FROM reservation_items ri JOIN reservations r ON ri.reservation_id=r.reservation_id WHERE r.order_id=?", order);
            inventoryDb.update("DELETE FROM reservations WHERE order_id=?", order);
            inventoryDb.update("DELETE FROM inventory_orders WHERE order_id=?", order);
        }
        assertSeedUnchanged();
    }
    void assertSeedUnchanged() {
        if (!productSeed.equals(productSeed()) || !inventorySeed.equals(inventorySeed())) throw new IllegalStateException("Demo seed changed during test; investigate.");
    }
    private List<String> productSeed() {
        return productDb.queryForList("SELECT CONCAT_WS('|',product_id,name,COALESCE(description,'<null>'),unit_price,currency,status,price_version,updated_at) FROM products WHERE " + seedFilter + " ORDER BY product_id", String.class);
    }
    private List<String> inventorySeed() {
        return inventoryDb.queryForList("SELECT CONCAT_WS('|',product_id,on_hand_quantity,reserved_quantity,version) FROM inventory_stock WHERE " + seedFilter + " ORDER BY product_id", String.class);
    }
    @FunctionalInterface private interface Handler { void handle(HttpExchange exchange) throws Exception; }
    private HttpServer server(Handler handler) {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.setExecutor(executor);
            server.createContext("/", exchange -> {
                active.incrementAndGet();
                try { handler.handle(exchange); }
                catch (Exception ignored) { try { send(exchange, 503, Map.of("error", Map.of("code", "DEPENDENCY_UNAVAILABLE"))); } catch (Exception ignoredAgain) { } }
                finally { exchange.close(); active.decrementAndGet(); }
            });
            server.start(); return server;
        } catch (IOException e) { throw new IllegalStateException("Cannot start isolated test server.", e); }
    }
    private void proxy(HttpExchange exchange, boolean product) throws Exception {
        String path = exchange.getRequestURI().getPath(), body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (product) quotes.incrementAndGet();
        if (!product && exchange.getRequestMethod().equals("POST") && path.endsWith("/reservations")) reserves.incrementAndGet();
        if (!product && path.endsWith("/confirm")) confirms.incrementAndGet();
        String mode = fault.get();
        if ((product && mode.equals("PRODUCT_503")) || (!product && mode.equals("INVENTORY_503"))) {
            send(exchange, 503, Map.of("error", Map.of("code", "DEPENDENCY_UNAVAILABLE"))); return;
        }
        if (product && mode.equals("PRODUCT_TIMEOUT")) Thread.sleep(3500);
        var request = HttpRequest.newBuilder(URI.create(required(product ? "TEST_PRODUCT_URL" : "TEST_INVENTORY_URL") + exchange.getRequestURI())).timeout(Duration.ofSeconds(10));
        for (String header : List.of("Authorization", "Content-Type", "Accept", "X-Correlation-ID", "Idempotency-Key")) {
            String value = exchange.getRequestHeaders().getFirst(header);
            if (value != null) request.header(header, value);
        }
        var reply = http.send(request.method(exchange.getRequestMethod(), body.isEmpty() ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofByteArray());
        if (!product && exchange.getRequestMethod().equals("POST") && ((mode.equals("RESERVE_RESPONSE_LOST") && path.endsWith("/reservations"))
                || (mode.equals("CONFIRM_RESPONSE_LOST") && path.endsWith("/confirm")))) Thread.sleep(3500);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(reply.statusCode(), reply.body().length);
        if (product && mode.equals("PRODUCT_BODY_TIMEOUT")) Thread.sleep(3500);
        exchange.getResponseBody().write(reply.body());
    }
    @SuppressWarnings("unchecked")
    private synchronized void payment(HttpExchange exchange) throws Exception {
        if (!Objects.equals(exchange.getRequestHeaders().getFirst("Authorization"), "Bearer " + paymentToken)) {
            send(exchange, 401, Map.of("error", Map.of("code", "UNAUTHENTICATED"))); return;
        }
        if (paymentUnavailable) { send(exchange, 503, Map.of("error", Map.of("code", "DEPENDENCY_UNAVAILABLE"))); return; }
        String path = exchange.getRequestURI().getPath();
        if (exchange.getRequestMethod().equals("GET")) {
            String order = path.substring(path.lastIndexOf('/') + 1);
            Map<String,Object> view = payments.get(order);
            CountDownLatch entered = paymentReadEntered, release = paymentReadRelease;
            if (entered != null && release != null) {
                entered.countDown();
                if (!release.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test payment gate timed out.");
            }
            send(exchange, view == null ? 404 : 200, view == null ? Map.of("error", Map.of("code", "PAYMENT_NOT_FOUND")) : Map.of("data", view));
            return;
        }
        Map<String,Object> request = mapper.readValue(exchange.getRequestBody().readAllBytes(), Map.class);
        String order = request.get("orderId").toString();
        Map<String,Object> current = payments.get(order);
        if (path.endsWith("/closures")) {
            if (current == null) { current = paymentView(order, null, null, "CLOSED"); payments.put(order, current); }
            current.put("closureRequested", true);
            send(exchange, Set.of("PENDING", "UNKNOWN").contains(current.get("status")) ? 202 : 200, Map.of("data", current));
        } else if (path.endsWith("/refunds")) {
            if (current == null || !Boolean.TRUE.equals(current.get("closureRequested"))) throw new IllegalStateException("Invalid test refund.");
            if (current.get("status").equals("SUCCEEDED")) {
                current.put("status", "REFUNDED"); current.put("version", 3); refunds.incrementAndGet();
            }
            send(exchange, 200, Map.of("data", current));
        } else {
            if (current == null) {
                var contextReply = direct(orderUrl, callbackToken, "GET", "/internal/v1/orders/" + order + "/payment-context", null, null);
                var context = mapper.readTree(contextReply.body()).get("data");
                if (contextReply.statusCode() != 200 || !context.get("paymentAllowed").asBoolean()
                        || context.get("totalAmount").asLong() != ((Number)request.get("expectedAmount")).longValue()) throw new IllegalStateException("Test Payment context mismatch.");
                String outcome = context.get("simulationScenario").asText().equals("DECLINE") ? "FAILED" : paymentOutcome;
                current = paymentView(order, request.get("reservationId").toString(), ((Number)request.get("expectedAmount")).longValue(), outcome);
                payments.put(order, current);
            }
            Map<String,Object> accepted = new LinkedHashMap<>(current);
            accepted.put("status", "PENDING"); accepted.put("completedAt", null); accepted.put("version", 1); accepted.put("failureCode", null);
            send(exchange, 202, Map.of("data", accepted));
        }
    }
    private Map<String,Object> paymentView(String order, String reservation, Long amount, String status) {
        String now = com.distributedshop.order.dto.UtcTimestamp.format(Instant.now());
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("paymentId", UUID.randomUUID().toString()); result.put("orderId", order); result.put("reservationId", reservation);
        result.put("amount", amount); result.put("currency", "VND"); result.put("status", status); result.put("closureRequested", status.equals("CLOSED"));
        result.put("failureCode", status.equals("FAILED") ? "SIMULATED_DECLINE" : null);
        result.put("createdAt", now); result.put("updatedAt", now); result.put("completedAt", Set.of("PENDING", "UNKNOWN").contains(status) ? null : now); result.put("version", 2);
        return result;
    }
    void succeededPayment(String order, String reservation, long amount) { payments.put(order, paymentView(order, reservation, amount, "SUCCEEDED")); }
    private void send(HttpExchange exchange, int status, Object value) throws IOException {
        byte[] bytes = mapper.writeValueAsBytes(value);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length); exchange.getResponseBody().write(bytes);
    }
    private HttpResponse<String> direct(String origin, String token, String method, String path, String body, String key) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token).header("X-Correlation-ID", UUID.randomUUID().toString());
        if (body != null) request.header("Content-Type", "application/json");
        if (key != null) request.header("Idempotency-Key", key);
        return http.send(request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
    void drain() {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (active.get() != 0 && System.nanoTime() < deadline) {
            try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("Interrupted test cleanup."); }
        }
        if (active.get() != 0) throw new IllegalStateException("Test requests still in flight; refusing to reset fixtures.");
    }
    private static JdbcTemplate database(String name, String password) {
        return new JdbcTemplate(new DriverManagerDataSource("jdbc:mysql://127.0.0.1:" + required("TEST_MYSQL_PORT") + "/" + name + "_db?connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true", name + "_user", password));
    }
    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Run Test-Order.ps1 with existing demo peers; missing " + name);
        return value;
    }
    static String randomToken() { return UUID.randomUUID().toString().replace("-", "") + UUID.randomUUID().toString().replace("-", ""); }
    private static String url(HttpServer server) { return "http://127.0.0.1:" + server.getAddress().getPort(); }
    @Override public void close() {
        drain(); productProxy.stop(0); inventoryProxy.stop(0); paymentDouble.stop(0); executor.shutdownNow(); http.shutdownNow();
        assertSeedUnchanged();
        for (String id : List.of(sku, emptySku)) {
            if (inventoryDb.queryForObject("SELECT reserved_quantity FROM inventory_stock WHERE product_id=?", Integer.class, id) != 0) throw new IllegalStateException("Fixture still holds stock; not deleting.");
            inventoryDb.update("DELETE FROM inventory_stock WHERE product_id=?", id);
            productDb.update("DELETE FROM products WHERE product_id=?", id);
        }
    }
}
