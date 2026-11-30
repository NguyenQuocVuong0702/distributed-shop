package com.distributedshop.order.dto;

import java.util.List;

public record OrderView(String orderId, String customerId, String status, List<Line> items,
        String currency, long totalAmount, String pricedAt, String reservationId, String paymentId,
        boolean cancellationRequested, String failureCode, String createdAt, String updatedAt, long version) {
    public record Line(String productId, String productName, int quantity, long unitPrice, long lineAmount, long priceVersion) { }
}
