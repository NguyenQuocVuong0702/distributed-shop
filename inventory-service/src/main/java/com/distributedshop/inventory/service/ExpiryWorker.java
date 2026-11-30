package com.distributedshop.inventory.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "inventory.expiry.enabled", havingValue = "true", matchIfMissing = true)
public class ExpiryWorker {
    private static final Logger log = LoggerFactory.getLogger(ExpiryWorker.class);
    private final InventoryService service;
    public ExpiryWorker(InventoryService service, @Value("${RECONCILIATION_INTERVAL_SECONDS:5}") long interval) {
        if (interval <= 0) throw new IllegalStateException("RECONCILIATION_INTERVAL_SECONDS phải dương.");
        this.service = service;
    }
    @Scheduled(fixedDelayString = "${RECONCILIATION_INTERVAL_SECONDS:5}000")
    public void run() {
        try { service.expireDue(); }
        catch (RuntimeException e) { log.warn("Expire chưa hoàn tất; sẽ thử lại ở lượt sau, không thay trạng thái giả."); }
    }
}
