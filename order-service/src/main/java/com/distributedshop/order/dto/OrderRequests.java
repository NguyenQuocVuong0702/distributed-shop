package com.distributedshop.order.dto;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import com.fasterxml.jackson.annotation.Nulls;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

public final class OrderRequests {
    private OrderRequests() { }
    public enum Scenario { APPROVE, DECLINE, DELAYED_APPROVE, DELAYED_DECLINE }
    public record Item(@NotNull @Pattern(regexp = UuidValue.PATTERN) String productId,
                       @NotNull @Min(1) @Max(999) Integer quantity) { }
    @JsonPropertyOrder({"items", "simulationScenario"})
    public static final class Create {
        @NotNull @Size(min = 1, max = 50) private List<@NotNull @Valid Item> items;
        private Scenario simulationScenario = Scenario.APPROVE;
        public Create() { }
        public Create(List<Item> items, Scenario scenario) {
            this.items = items;
            simulationScenario = scenario == null ? Scenario.APPROVE : scenario;
        }
        @JsonProperty("items") public List<Item> items() { return items; }
        public void setItems(List<Item> items) { this.items = items; }
        @JsonProperty("simulationScenario") public Scenario simulationScenario() { return simulationScenario; }
        @JsonSetter(value = "simulationScenario", nulls = Nulls.FAIL)
        public void setSimulationScenario(Scenario scenario) { simulationScenario = scenario; }
    }
    public record Cancellation(@NotNull @Pattern(regexp = "CUSTOMER_REQUESTED") String reason) { }
    public record PaymentResult(
            @NotNull @Pattern(regexp = UuidValue.PATTERN) String eventId,
            @NotNull @Pattern(regexp = "PaymentSucceeded|PaymentFailed|PaymentRefunded") String eventType,
            @NotNull @Min(1) @Max(1) Integer schemaVersion,
            @NotNull @Pattern(regexp = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}\\.\\d{3}Z") String occurredAt,
            @NotNull @Pattern(regexp = UuidValue.PATTERN) String correlationId,
            @NotNull @Valid PaymentData data) { }
    public record PaymentData(
            @NotNull @Pattern(regexp = UuidValue.PATTERN) String paymentId,
            @NotNull @Pattern(regexp = UuidValue.PATTERN) String orderId,
            @NotNull @Pattern(regexp = UuidValue.PATTERN) String reservationId,
            @NotNull @Pattern(regexp = "SUCCEEDED|FAILED|REFUNDED") String status,
            @NotNull @Min(0) @Max(9000000000000L) Long amount,
            @NotNull @Pattern(regexp = "VND") String currency,
            String failureCode,
            @NotNull @Min(1) Long paymentVersion) { }
}
