package com.distributedshop.product.dto;

import com.distributedshop.product.entity.Product;

public record ProductResponse(String productId, String name, String description, long unitPrice,
                              String currency, String status, long priceVersion, String updatedAt) {
    public static ProductResponse from(Product p) {
        return new ProductResponse(p.getProductId().toString(), p.getName(), p.getDescription(), p.getUnitPrice(),
                p.getCurrency(), p.getStatus(), p.getPriceVersion(), UtcTimestamp.format(p.getUpdatedAt()));
    }
}
