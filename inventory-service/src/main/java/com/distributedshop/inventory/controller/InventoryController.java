package com.distributedshop.inventory.controller;

import com.distributedshop.inventory.dto.*;
import com.distributedshop.inventory.dto.InventoryRequests.*;
import com.distributedshop.inventory.exception.ApiException;
import com.distributedshop.inventory.security.CorrelationFilter;
import com.distributedshop.inventory.service.InventoryService;
import com.distributedshop.inventory.service.InventoryService.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Collections;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/internal/v1/inventory")
public class InventoryController {
    private final InventoryService service;
    public InventoryController(InventoryService service) { this.service = service; }
    @PostMapping(value = "/availability", consumes = "application/json")
    public ApiResponse<AvailabilityView> availability(@Valid @RequestBody Availability request) {
        return ApiResponse.of(service.availability(request.items()));
    }
    @PostMapping(value = "/reservations", consumes = "application/json")
    public ResponseEntity<String> reserve(@Valid @RequestBody Reserve request, HttpServletRequest http) {
        return response(service.reserve(context(http), http.getRequestURI(), key(http), request));
    }
    @GetMapping("/reservations/{reservationId}")
    public ApiResponse<ReservationView> get(@PathVariable String reservationId) {
        UuidValue.parse(reservationId);
        return ApiResponse.of(service.get(reservationId, false));
    }
    @GetMapping("/reservations/by-order/{orderId}")
    public ApiResponse<ReservationView> getByOrder(@PathVariable String orderId) {
        UuidValue.parse(orderId);
        return ApiResponse.of(service.get(orderId, true));
    }
    @PostMapping(value = "/reservations/{reservationId}/confirm", consumes = "application/json")
    public ResponseEntity<String> confirm(@PathVariable String reservationId, @Valid @RequestBody Confirm request, HttpServletRequest http) {
        UuidValue.parse(reservationId);
        return response(service.confirm(context(http), http.getRequestURI(), key(http), reservationId, request));
    }
    @PostMapping(value = "/reservations/by-order/{orderId}/release", consumes = "application/json")
    public ResponseEntity<String> release(@PathVariable String orderId, @Valid @RequestBody Release request, HttpServletRequest http) {
        UuidValue.parse(orderId);
        return response(service.release(context(http), http.getRequestURI(), key(http), orderId, request));
    }
    @PostMapping(value = "/reservations/{reservationId}/returns", consumes = "application/json")
    public ResponseEntity<String> returns(@PathVariable String reservationId, @Valid @RequestBody Return request, HttpServletRequest http) {
        UuidValue.parse(reservationId);
        return response(service.returns(context(http), http.getRequestURI(), key(http), reservationId, request));
    }
    private Context context(HttpServletRequest request) {
        return new Context(request.getUserPrincipal().getName(), (String) request.getAttribute(CorrelationFilter.ATTRIBUTE));
    }
    private String key(HttpServletRequest request) {
        var values = Collections.list(request.getHeaders("Idempotency-Key"));
        if (values.isEmpty()) throw new ApiException(400, "IDEMPOTENCY_KEY_REQUIRED", "Yêu cầu Idempotency-Key.");
        if (values.size() != 1 || !values.getFirst().matches("[A-Za-z0-9._:-]{16,128}")) {
            throw new ApiException(400, "INVALID_HEADER", "Idempotency-Key không hợp lệ.");
        }
        return values.getFirst();
    }
    private ResponseEntity<String> response(Outcome result) {
        var builder = ResponseEntity.status(result.status()).contentType(MediaType.APPLICATION_JSON);
        if (result.location() != null) builder.header("Location", result.location());
        if (result.replayed()) builder.header("Idempotency-Replayed", "true");
        if (result.status() == 409 && result.body().contains("\"REQUEST_IN_PROGRESS\"")) builder.header("Retry-After", "1");
        return builder.body(result.body());
    }
}
