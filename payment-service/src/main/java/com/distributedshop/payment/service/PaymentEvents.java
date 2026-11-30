package com.distributedshop.payment.service;

import com.distributedshop.payment.config.PaymentSettings;
import com.distributedshop.payment.repository.PaymentRepository;
import com.distributedshop.payment.repository.PaymentRepository.Payment;
import java.util.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class PaymentEvents {
    private final PaymentRepository repository; private final JsonMapper mapper; private final PaymentSettings settings;
    public PaymentEvents(PaymentRepository repository,JsonMapper mapper,PaymentSettings settings){this.repository=repository;this.mapper=mapper;this.settings=settings;}
    public void completed(Payment p){
        String type=switch(p.view().status()){case "SUCCEEDED"->"PaymentSucceeded";case "FAILED"->"PaymentFailed";case "REFUNDED"->"PaymentRefunded";default->throw new IllegalStateException("Không phát event cho trạng thái chưa kết luận.");};
        String eventId=UUID.randomUUID().toString();
        Map<String,Object> data=new LinkedHashMap<>();
        data.put("paymentId",p.view().paymentId());data.put("orderId",p.view().orderId());data.put("reservationId",p.view().reservationId());
        data.put("status",p.view().status());data.put("amount",p.view().amount());data.put("currency",p.view().currency());
        data.put("failureCode",p.view().failureCode());data.put("paymentVersion",p.view().version());
        Map<String,Object> envelope=new LinkedHashMap<>();
        envelope.put("eventId",eventId);envelope.put("eventType",type);envelope.put("schemaVersion",1);
        envelope.put("occurredAt",p.view().completedAt());envelope.put("correlationId",p.correlation());envelope.put("data",data);
        repository.notification(p,type,eventId,mapper.writeValueAsString(envelope),settings.manualThreshold);
    }
}
