package com.distributedshop.order.config;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class OrderSettings {
    public final boolean accepting;
    public final Duration connectTimeout, requestTimeout;
    public final List<Long> retryBackoff;
    public final long reconciliationSeconds, manualReviewSeconds;
    public OrderSettings(@Value("${ORDER_ACCEPT_NEW_ORDERS:false}") boolean accepting,
                         @Value("${HTTP_CONNECT_TIMEOUT_SECONDS:1}") long connect,
                         @Value("${HTTP_REQUEST_TIMEOUT_SECONDS:3}") long request,
                         @Value("${RETRY_BACKOFF_SECONDS:1,2,4}") String backoff,
                         @Value("${RECONCILIATION_INTERVAL_SECONDS:5}") long reconciliation,
                         @Value("${MANUAL_REVIEW_THRESHOLD_SECONDS:900}") long manual) {
        retryBackoff = Arrays.stream(backoff.split(",", -1)).map(String::trim).map(Long::parseLong).toList();
        if (connect <= 0 || request < connect || retryBackoff.isEmpty()
                || retryBackoff.stream().anyMatch(v -> v <= 0) || reconciliation <= 0 || manual <= 0) {
            throw new IllegalStateException("Cấu hình timeout/backoff/reconciliation không hợp lệ.");
        }
        this.accepting = accepting; connectTimeout = Duration.ofSeconds(connect); requestTimeout = Duration.ofSeconds(request);
        reconciliationSeconds = reconciliation; manualReviewSeconds = manual;
    }
}
