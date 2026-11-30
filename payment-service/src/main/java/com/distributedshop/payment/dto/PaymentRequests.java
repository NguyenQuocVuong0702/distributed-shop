package com.distributedshop.payment.dto;

import jakarta.validation.constraints.*;

public final class PaymentRequests {
    private PaymentRequests() { }
    public record Create(@NotNull @Pattern(regexp=UuidValue.PATTERN) String orderId,
                         @NotNull @Pattern(regexp=UuidValue.PATTERN) String reservationId,
                         @NotNull @Min(0) @Max(9000000000000L) Long expectedAmount,
                         @NotNull @Pattern(regexp="VND") String currency) { }
    public record Closure(@NotNull @Pattern(regexp=UuidValue.PATTERN) String orderId,
                          @NotNull @Pattern(regexp="ORDER_COMPENSATION") String reason) { }
    public record Refund(@NotNull @Pattern(regexp=UuidValue.PATTERN) String orderId,
                         @NotNull @Pattern(regexp="ORDER_COMPENSATION") String reason) { }
}
