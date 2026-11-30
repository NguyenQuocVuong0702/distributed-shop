package com.distributedshop.order.service;

import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "order.worker.enabled", havingValue = "true", matchIfMissing = true)
public class OrderScheduler {
    private static final Logger log = LoggerFactory.getLogger(OrderScheduler.class);
    private final OrderWorker worker;
    public OrderScheduler(OrderWorker worker) { this.worker = worker; }
    @Scheduled(fixedDelayString = "${ORDER_WORKER_INTERVAL_MILLIS:500}")
    public void run() {
        try { worker.runOnce(); }
        catch (RuntimeException failure) { log.warn("Worker chưa đọc được công việc; sẽ thử lại, không mất tiến độ đã commit."); }
    }
}
