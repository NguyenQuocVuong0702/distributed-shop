package com.distributedshop.payment.service;

import com.distributedshop.payment.config.PaymentSettings;
import com.distributedshop.payment.exception.ApiException;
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
public class OrderClient implements AutoCloseable {
    public record Reply(int status,JsonNode json,long retryAfter) { }
    public record Context(String orderId,String reservationId,Long totalAmount,String currency,String simulationScenario,Boolean paymentAllowed,Long orderVersion) { }
    public static class Failure extends RuntimeException {
        public final String code; public final boolean retryable; public final long retryAfter;
        public Failure(String code,boolean retryable,long retryAfter){super(code);this.code=code;this.retryable=retryable;this.retryAfter=retryAfter;}
    }
    private final HttpClient client; private final PaymentSettings settings; private final JsonMapper mapper;
    private final String origin,token;
    public OrderClient(PaymentSettings settings,JsonMapper mapper,@Value("${ORDER_SERVICE_URL:http://127.0.0.1:8081}") String address,
                       @Value("${PAYMENT_TO_ORDER_TOKEN:}") String token){
        if(!token.matches("[A-Za-z0-9_-]{32,128}"))throw new IllegalStateException("Thiếu credential outbound Payment; giá trị được ẩn.");
        this.settings=settings;this.mapper=mapper;this.origin=origin(address);this.token=token;
        System.setProperty("jdk.httpclient.disableRetryConnect","true");System.setProperty("jdk.httpclient.enableAllMethodRetry","false");
        client=HttpClient.newBuilder().connectTimeout(settings.connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }
    public Context context(String order,String correlation){
        try {
            Reply reply=exchange(origin,token,"GET","/internal/v1/orders/"+order+"/payment-context",null,null,correlation);
            if(reply.status()==404)throw new ApiException(404,"ORDER_NOT_FOUND","Không tìm thấy đơn hàng.");
            requireSuccess(reply);
            Context data=mapper.treeToValue(reply.json().get("data"),Context.class);
            if(!order.equals(data.orderId())||data.totalAmount()==null||data.totalAmount()<0||data.totalAmount()>9000000000000L||!"VND".equals(data.currency())
                ||data.paymentAllowed()==null||data.orderVersion()==null||data.orderVersion()<1||!Set.of("APPROVE","DECLINE","DELAYED_APPROVE","DELAYED_DECLINE").contains(data.simulationScenario()))throw invalid();
            return data;
        }catch(ApiException e){throw e;}catch(RuntimeException e){throw new ApiException(503,"DEPENDENCY_UNAVAILABLE","Không xác minh được Order; chưa nhận thanh toán.");}
    }
    public void callback(String order,String eventId,String payload,String correlation){
        Reply reply=exchange(origin,token,"POST","/internal/v1/orders/"+order+"/payment-results",payload,"payment-result-"+eventId,correlation);
        requireSuccess(reply);
        try {
            JsonNode data=reply.json().get("data");
            if(reply.status()!=202||!eventId.equals(data.get("eventId").asText())||!data.get("accepted").isBoolean()||!data.get("accepted").asBoolean())throw invalid();
        }catch(RuntimeException e){throw invalid();}
    }
    private static void requireSuccess(Reply reply){
        if(reply.status()>=200&&reply.status()<300)return;
        JsonNode error=reply.json()==null?null:reply.json().get("error");
        String code=error==null||error.get("code")==null?"UNKNOWN":error.get("code").asText();
        throw new Failure("HTTP_"+reply.status(),reply.status()>=500||reply.status()==429||code.equals("REQUEST_IN_PROGRESS"),reply.retryAfter());
    }
    private static Failure invalid(){return new Failure("INVALID_ORDER_RESPONSE",false,0);}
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
