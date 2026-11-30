package com.distributedshop.product.service;

import com.distributedshop.product.exception.ApiException;

public final class Money {
    public static final long MAX_AMOUNT = 9_000_000_000_000L;
    private Money() { }
    public static long lineAmount(long price, int quantity) {
        try {
            if (price < 0 || price > MAX_AMOUNT || quantity < 1 || quantity > 999) throw outOfRange();
            return check(Math.multiplyExact(price, quantity));
        } catch (ArithmeticException e) { throw outOfRange(); }
    }
    public static long add(long total, long line) {
        try { return check(Math.addExact(total, line)); }
        catch (ArithmeticException e) { throw outOfRange(); }
    }
    private static long check(long value) { if (value < 0 || value > MAX_AMOUNT) throw outOfRange(); return value; }
    private static ApiException outOfRange() {
        return new ApiException(422, "AMOUNT_OUT_OF_RANGE", "Số tiền vượt giới hạn VND cho phép.");
    }
}
