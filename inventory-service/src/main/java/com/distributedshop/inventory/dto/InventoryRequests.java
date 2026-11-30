package com.distributedshop.inventory.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

public final class InventoryRequests {
    private InventoryRequests() { }
    public record Item(@NotNull @Pattern(regexp = UuidValue.PATTERN) String productId,
                       @NotNull @Min(1) @Max(999) Integer quantity) { }
    public record Availability(@NotNull @Size(min = 1, max = 50) List<@NotNull @Valid Item> items) { }
    public record Reserve(@NotNull @Pattern(regexp = UuidValue.PATTERN) String orderId,
                          @NotNull @Size(min = 1, max = 50) List<@NotNull @Valid Item> items) { }
    public record Confirm(@NotNull @Pattern(regexp = UuidValue.PATTERN) String orderId) { }
    public record Release(@NotNull @Pattern(regexp = "ORDER_COMPENSATION") String reason) { }
    public record Return(@NotNull @Pattern(regexp = UuidValue.PATTERN) String orderId,
                         @NotNull @Pattern(regexp = "ORDER_COMPENSATION") String reason) { }
}
