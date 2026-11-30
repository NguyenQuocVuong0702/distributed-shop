package com.distributedshop.product.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

public record PriceQuoteRequest(
        @NotNull(message = "items là bắt buộc.") @Size(min = 1, max = 50, message = "items cần từ 1 đến 50 dòng.")
        List<@NotNull @Valid Item> items) {
    public record Item(
            @NotNull @Pattern(regexp = UuidValue.PATTERN, message = "productId phải là UUID v4 lowercase.") String productId,
            @NotNull @Min(value = 1, message = "quantity phải từ 1 đến 999.")
            @Max(value = 999, message = "quantity phải từ 1 đến 999.") Integer quantity) { }
}
