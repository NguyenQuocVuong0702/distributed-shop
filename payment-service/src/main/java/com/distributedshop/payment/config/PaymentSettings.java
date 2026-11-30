package com.distributedshop.payment.config;

import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class PaymentSettings {
    public final Duration connectTimeout, requestTimeout;
    public final List<Long> backoff;
    public final long reconciliation, manualThreshold, simulationDelay;
    public PaymentSettings(@Value("${HTTP_CONNECT_TIMEOUT_SECONDS:1}") long connect,
                           @Value("${HTTP_REQUEST_TIMEOUT_SECONDS:3}") long request,
                           @Value("${RETRY_BACKOFF_SECONDS:1,2,4}") String retry,
                           @Value("${RECONCILIATION_INTERVAL_SECONDS:5}") long reconcile,
                           @Value("${MANUAL_REVIEW_THRESHOLD_SECONDS:900}") long manual,
                           @Value("${PAYMENT_SIMULATION_DELAY_SECONDS:30}") long delay) {
        backoff = Arrays.stream(retry.split(",", -1)).map(String::trim).map(Long::parseLong).toList();
        if (connect <= 0 || request < connect || reconcile <= 0 || manual <= 0 || delay <= 0
                || backoff.isEmpty() || backoff.stream().anyMatch(value -> value <= 0)) {
            throw new IllegalStateException("Cấu hình timeout/retry/delay Payment không hợp lệ.");
        }
        connectTimeout = Duration.ofSeconds(connect); requestTimeout = Duration.ofSeconds(request);
        reconciliation = reconcile; manualThreshold = manual; simulationDelay = delay;
    }
}
