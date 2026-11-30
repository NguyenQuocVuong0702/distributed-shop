package com.distributedshop.order.service;

import com.distributedshop.order.config.OrderSettings;
import com.distributedshop.order.dto.*;
import com.distributedshop.order.dto.OrderRequests.*;
import com.distributedshop.order.exception.ApiException;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PeerClient implements AutoCloseable {
    public record Reply(int status, JsonNode json, long retryAfter) { }
    public record Quote(List<OrderView.Line> items, long totalAmount, Instant pricedAt) { }
    public record Reservation(String reservationId, String orderId, String status, List<Item> items, String expiresAt,
                              String failureCode, String createdAt, String updatedAt, long version) { }
    public record Payment(String paymentId, String orderId, String reservationId, String status, Long amount, String currency,
                          boolean closureRequested, String failureCode, String createdAt, String updatedAt, String completedAt, long version) { }
    public static class Failure extends RuntimeException {
        public final String code;
        public final boolean retryable;
        public final long retryAfter;
        public Failure(String code, boolean retryable, long retryAfter) {
            super(code); this.code = code; this.retryable = retryable; this.retryAfter = retryAfter;
        }
    }
    private final HttpClient client;
    private final OrderSettings settings;
    private final JsonMapper mapper;
    private final String product, inventory, payment, productToken, inventoryToken, paymentToken;
    public PeerClient(OrderSettings settings, JsonMapper mapper,
                      @Value("${PRODUCT_SERVICE_URL:http://127.0.0.1:8082}") String product,
                      @Value("${INVENTORY_SERVICE_URL:http://127.0.0.1:8083}") String inventory,
                      @Value("${PAYMENT_SERVICE_URL:http://127.0.0.1:8084}") String payment,
                      @Value("${ORDER_TO_PRODUCT_TOKEN:}") String productToken,
                      @Value("${ORDER_TO_INVENTORY_TOKEN:}") String inventoryToken,
                      @Value("${ORDER_TO_PAYMENT_TOKEN:}") String paymentToken) {
        this.settings = settings; this.mapper = mapper;
        this.product = origin(product); this.inventory = origin(inventory); this.payment = origin(payment);
        for (String token : List.of(productToken, inventoryToken, paymentToken)) {
            if (!token.matches("[A-Za-z0-9_-]{32,128}")) throw new IllegalStateException("Thiếu credential outbound bắt buộc; giá trị được ẩn.");
        }
        if (new HashSet<>(List.of(productToken, inventoryToken, paymentToken)).size() != 3) throw new IllegalStateException("Credential cặp dịch vụ phải khác nhau.");
        this.productToken = productToken; this.inventoryToken = inventoryToken; this.paymentToken = paymentToken;
        System.setProperty("jdk.httpclient.disableRetryConnect", "true");
        System.setProperty("jdk.httpclient.enableAllMethodRetry", "false");
        client = HttpClient.newBuilder().connectTimeout(settings.connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }
    public Quote quote(Create request, String correlation) {
        Reply reply;
        try { reply = exchange(product, productToken, "POST", "/internal/v1/products/price-quotes", mapper.writeValueAsString(Map.of("items", request.items())), null, correlation); }
        catch (Failure e) { throw new ApiException(503, "DEPENDENCY_UNAVAILABLE", "Product chưa sẵn sàng; chưa nhận đơn."); }
        if (reply.status() == 404 && code(reply).equals("PRODUCT_NOT_FOUND")) throw new ApiException(404, "PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm.");
        if (reply.status() == 422 && Set.of("PRODUCT_INACTIVE", "AMOUNT_OUT_OF_RANGE").contains(code(reply))) {
            throw new ApiException(422, code(reply), "Product từ chối quote.");
        }
        try {
            requireSuccess(reply);
            JsonNode data = reply.json().get("data");
            if (!"VND".equals(data.get("currency").asText())) throw invalid();
            for (JsonNode row : data.get("items")) {
                for (String field : List.of("quantity", "unitPrice", "lineAmount", "priceVersion")) {
                    if (row.get(field) == null || !row.get(field).isIntegralNumber() || !row.get(field).canConvertToLong()) throw invalid();
                }
            }
            List<OrderView.Line> lines = mapper.convertValue(data.get("items"), mapper.getTypeFactory().constructCollectionType(List.class, OrderView.Line.class));
            Map<String, Integer> wanted = new HashMap<>();
            request.items().forEach(item -> wanted.put(item.productId(), item.quantity()));
            long total = 0;
            Set<String> seen = new HashSet<>();
            if (lines.size() != wanted.size()) throw invalid();
            for (OrderView.Line line : lines) {
                if (!seen.add(line.productId()) || !Objects.equals(wanted.get(line.productId()), line.quantity())
                        || line.productName() == null || line.productName().isBlank() || line.productName().length() > 200 || line.priceVersion() < 1) throw invalid();
                long amount = Money.lineAmount(line.unitPrice(), line.quantity());
                if (amount != line.lineAmount()) throw invalid();
                total = Money.add(total, amount);
            }
            if (!data.get("totalAmount").isIntegralNumber() || !data.get("totalAmount").canConvertToLong() || data.get("totalAmount").asLong() != total) throw invalid();
            String pricedAt = data.get("pricedAt").asText();
            if (!pricedAt.matches(".*\\.\\d{3}Z")) throw invalid();
            return new Quote(lines.stream().sorted(Comparator.comparing(OrderView.Line::productId)).toList(), total, Instant.parse(pricedAt));
        } catch (RuntimeException e) {
            if (e instanceof ApiException a && a.code().equals("AMOUNT_OUT_OF_RANGE")) throw a;
            throw new ApiException(503, "DEPENDENCY_UNAVAILABLE", "Product trả quote chưa thể xác minh.");
        }
    }
    public Reply inventory(String method, String route, String body, String key, String correlation) {
        return exchange(inventory, inventoryToken, method, route, body, key, correlation);
    }
    public Reply payment(String method, String route, String body, String key, String correlation) {
        return exchange(payment, paymentToken, method, route, body, key, correlation);
    }
    public Reservation reservation(String orderId, String correlation) {
        Reply reply = inventory("GET", "/internal/v1/inventory/reservations/by-order/" + orderId, null, null, correlation);
        if (reply.status() == 404 && code(reply).equals("RESERVATION_NOT_FOUND")) return null;
        requireSuccess(reply);
        try { return mapper.treeToValue(reply.json().get("data"), Reservation.class); }
        catch (RuntimeException e) { throw invalid(); }
    }
    public Payment payment(String orderId, String correlation) {
        Reply reply = payment("GET", "/internal/v1/payments/by-order/" + orderId, null, null, correlation);
        if (reply.status() == 404 && code(reply).equals("PAYMENT_NOT_FOUND")) return null;
        requireSuccess(reply);
        try { return mapper.treeToValue(reply.json().get("data"), Payment.class); }
        catch (RuntimeException e) { throw invalid(); }
    }
    public static String code(Reply reply) {
        JsonNode error = reply.json() == null ? null : reply.json().get("error");
        return error == null || error.get("code") == null ? "UNKNOWN_PEER_ERROR" : error.get("code").asText();
    }
    public static void requireSuccess(Reply reply) {
        if (reply.status() >= 200 && reply.status() < 300) return;
        boolean retry = reply.status() >= 500 || reply.status() == 429 || code(reply).equals("REQUEST_IN_PROGRESS");
        throw new Failure("HTTP_" + reply.status(), retry, reply.retryAfter());
    }
    public static Failure invalid() { return new Failure("INVALID_PEER_RESPONSE", false, 0); }
    private Reply exchange(String origin, String token, String method, String route, String body, String key, String correlation) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("Không gọi REST trong transaction database.");
        var request = HttpRequest.newBuilder(URI.create(origin + route)).timeout(settings.requestTimeout)
                .header("Authorization", "Bearer " + token).header("Accept", "application/json").header("X-Correlation-ID", correlation);
        if (key != null) request.header("Idempotency-Key", key);
        if (body != null) request.header("Content-Type", "application/json");
        var message = request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8)).build();
        CompletableFuture<HttpResponse<String>> future = client.sendAsync(message, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            HttpResponse<String> response = future.get(settings.requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
            long after = 0;
            try { after = Long.parseLong(response.headers().firstValue("Retry-After").orElse("0")); }
            catch (NumberFormatException ignored) {
                try {
                    String value = response.headers().firstValue("Retry-After").orElse("");
                    var when = java.time.ZonedDateTime.parse(value, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
                    long millis = java.time.Duration.between(Instant.now(), when).toMillis();
                    after = millis <= 0 ? 0 : Math.addExact(millis, 999) / 1000;
                } catch (RuntimeException invalidHint) { after = 0; }
            }
            return new Reply(response.statusCode(), mapper.readTree(response.body()), Math.max(0, after));
        } catch (InterruptedException e) {
            future.cancel(true); Thread.currentThread().interrupt(); throw new Failure("INTERRUPTED", true, 0);
        } catch (TimeoutException e) {
            future.cancel(true); throw new Failure("UPSTREAM_TIMEOUT", true, 0);
        } catch (ExecutionException e) {
            future.cancel(true); throw new Failure("DEPENDENCY_UNAVAILABLE", true, 0);
        } catch (RuntimeException e) {
            throw invalid();
        }
    }
    private static String origin(String value) {
        URI uri = URI.create(value);
        if (uri.getHost() == null || !Set.of("http", "https").contains(uri.getScheme()) || !uri.getRawPath().isEmpty()
                || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null) throw new IllegalStateException("Service URL phải là origin hợp lệ.");
        return value;
    }
    @Override public void close() { client.shutdownNow(); }
}
