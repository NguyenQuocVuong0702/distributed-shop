package com.distributedshop.payment.service;

import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="payment.worker.enabled",havingValue="true",matchIfMissing=true)
public class PaymentScheduler {
    private static final Logger log=LoggerFactory.getLogger(PaymentScheduler.class);
    private final PaymentWorker worker;
    public PaymentScheduler(PaymentWorker worker){this.worker=worker;}
    @Scheduled(fixedDelayString="${PAYMENT_WORKER_INTERVAL_MILLIS:500}")
    public void run(){
        try{worker.simulate();worker.deliver();}catch(RuntimeException error){log.warn("Payment worker sẽ thử lại; không xóa tiến độ đã lưu.");}
    }
}
