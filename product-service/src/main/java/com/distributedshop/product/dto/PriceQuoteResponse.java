package com.distributedshop.product.dto;

import java.util.List;

public record PriceQuoteResponse(List<Line> items, String currency, long totalAmount, String pricedAt) {
    public record Line(String productId, String productName, int quantity, long unitPrice, long lineAmount, long priceVersion) { }
}
