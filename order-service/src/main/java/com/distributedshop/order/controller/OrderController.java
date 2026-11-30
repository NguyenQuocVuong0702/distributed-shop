package com.distributedshop.order.controller;

import com.distributedshop.order.dto.*;
import com.distributedshop.order.dto.OrderRequests.*;
import com.distributedshop.order.exception.ApiException;
import com.distributedshop.order.security.CorrelationFilter;
import com.distributedshop.order.service.*;
import com.distributedshop.order.service.OrderService.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.*;
import org.springframework.http.*;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.*;

@RestController
public class OrderController {
    private final OrderService service;
    public OrderController(OrderService service) { this.service = service; }
    @PostMapping(value = "/api/v1/orders", consumes = "application/json")
    public ResponseEntity<String> create(@Valid @RequestBody Create request, HttpServletRequest http) {
        return response(service.create(context(http), http.getRequestURI(), key(http), request));
    }
    @GetMapping("/api/v1/orders/{orderId}")
    public ApiResponse<OrderView> get(@PathVariable String orderId, HttpServletRequest http) {
        UuidValue.parse(orderId);
        return ApiResponse.of(service.get(orderId, context(http).customerId()));
    }
    @GetMapping("/api/v1/orders")
    public ApiResponse<List<OrderView>> list(@RequestParam MultiValueMap<String,String> query, HttpServletRequest http) {
        if (!Set.of("page", "size", "status").containsAll(query.keySet()) || query.values().stream().anyMatch(v -> v.size() != 1)) throw invalidQuery();
        int page = number(query.getFirst("page"), 0), size = number(query.getFirst("size"), 20);
        if (size < 1 || size > 100) throw invalidQuery();
        OrderState status = null;
        try { if (query.containsKey("status")) status = OrderState.valueOf(query.getFirst("status")); }
        catch (IllegalArgumentException e) { throw invalidQuery(); }
        return service.list(context(http).customerId(), page, size, status);
    }
    @PostMapping(value = "/api/v1/orders/{orderId}/cancellations", consumes = "application/json")
    public ResponseEntity<String> cancel(@PathVariable String orderId, @Valid @RequestBody Cancellation request, HttpServletRequest http) {
        UuidValue.parse(orderId);
        return response(service.cancel(context(http), http.getRequestURI(), key(http), orderId, request));
    }
    @GetMapping("/internal/v1/orders/{orderId}/payment-context")
    public ApiResponse<Map<String,Object>> paymentContext(@PathVariable String orderId) {
        UuidValue.parse(orderId);
        return ApiResponse.of(service.paymentContext(orderId));
    }
    @PostMapping(value = "/internal/v1/orders/{orderId}/payment-results", consumes = "application/json")
    public ResponseEntity<String> paymentResult(@PathVariable String orderId, @Valid @RequestBody PaymentResult event, HttpServletRequest http) {
        UuidValue.parse(orderId);
        return response(service.paymentResult(context(http), http.getRequestURI(), key(http), orderId, event));
    }
    private Context context(HttpServletRequest request) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return new Context(auth.getName(), auth.getDetails() instanceof String s ? s : null,
                (String)request.getAttribute(CorrelationFilter.ATTRIBUTE));
    }
    private String key(HttpServletRequest request) {
        var keys = Collections.list(request.getHeaders("Idempotency-Key"));
        if (keys.isEmpty()) throw new ApiException(400, "IDEMPOTENCY_KEY_REQUIRED", "Yêu cầu Idempotency-Key.");
        if (keys.size() != 1 || !keys.getFirst().matches("[A-Za-z0-9._:-]{16,128}")) throw new ApiException(400, "INVALID_HEADER", "Idempotency-Key không hợp lệ.");
        return keys.getFirst();
    }
    private ResponseEntity<String> response(Outcome result) {
        var builder = ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON);
        if (result.location() != null) builder.header("Location", result.location());
        if (result.replayed()) builder.header("Idempotency-Replayed", "true");
        if (result.status() == 409 && result.body().contains("\"REQUEST_IN_PROGRESS\"")) builder.header("Retry-After", "1");
        return builder.body(result.body());
    }
    private int number(String value, int fallback) {
        if (value == null) return fallback;
        try { if (!value.matches("0|[1-9][0-9]*")) throw invalidQuery(); return Integer.parseInt(value); }
        catch (NumberFormatException e) { throw invalidQuery(); }
    }
    private static ApiException invalidQuery() { return new ApiException(400, "VALIDATION_ERROR", "Phân trang hoặc bộ lọc không hợp lệ."); }
}
