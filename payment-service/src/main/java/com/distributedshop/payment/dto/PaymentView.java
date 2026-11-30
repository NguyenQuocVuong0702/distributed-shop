package com.distributedshop.payment.dto;

public record PaymentView(String paymentId, String orderId, String reservationId, String status, Long amount,
                          String currency, boolean closureRequested, String failureCode, String createdAt,
                          String updatedAt, String completedAt, long version) { }
