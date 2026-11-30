package com.distributedshop.order.service;

import java.util.Set;

public enum OrderState {
    PENDING, RESERVING, PAYMENT_PENDING, PAYMENT_UNKNOWN, CONFIRMING, COMPENSATING,
    MANUAL_REVIEW, CONFIRMED, REJECTED, CANCELLED;
    public boolean terminal() { return Set.of(CONFIRMED, REJECTED, CANCELLED).contains(this); }
    public boolean cancellable() { return Set.of(PENDING, RESERVING, PAYMENT_PENDING, PAYMENT_UNKNOWN).contains(this); }
    public boolean permits(OrderState target) {
        if (this == target) return true;
        if (terminal() || this == MANUAL_REVIEW) return false;
        if (target == MANUAL_REVIEW) return true;
        return switch (this) {
            case PENDING -> Set.of(RESERVING, COMPENSATING).contains(target);
            case RESERVING -> Set.of(PAYMENT_PENDING, REJECTED, COMPENSATING).contains(target);
            case PAYMENT_PENDING -> Set.of(PAYMENT_UNKNOWN, CONFIRMING, COMPENSATING).contains(target);
            case PAYMENT_UNKNOWN -> Set.of(PAYMENT_PENDING, CONFIRMING, COMPENSATING).contains(target);
            case CONFIRMING -> Set.of(CONFIRMED, COMPENSATING).contains(target);
            case COMPENSATING -> target == CANCELLED;
            default -> false;
        };
    }
}
