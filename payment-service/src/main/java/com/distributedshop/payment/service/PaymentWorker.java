package com.distributedshop.payment.service;

import com.distributedshop.payment.config.*;
import com.distributedshop.payment.repository.PaymentRepository;
import com.distributedshop.payment.repository.PaymentRepository.*;
import java.time.Instant;
import java.util.*;
import org.slf4j.*;
import org.springframework.stereotype.Component;

@Component
public class PaymentWorker {
    private static final Logger log=LoggerFactory.getLogger(PaymentWorker.class);
    private final PaymentRepository repository;private final LocalTransactions transactions;private final PaymentSettings settings;
    private final PaymentEvents events;private final OrderClient orders;
    public PaymentWorker(PaymentRepository repository,LocalTransactions transactions,PaymentSettings settings,PaymentEvents events,OrderClient orders){
        this.repository=repository;this.transactions=transactions;this.settings=settings;this.events=events;this.orders=orders;
    }
    public void simulate(){
        for(String order:repository.duePayments()){
            try{transactions.run(()->{
                repository.lockOrder(order);Payment p=repository.byOrder(order,true).orElseThrow();
                if(!Set.of("PENDING","UNKNOWN").contains(p.view().status()))return null;
                Work work=repository.work(p.view().paymentId());Instant now=repository.now();
                if(work.startedAt()==null){
                    if(p.view().closureRequested()){repository.change(p,"CLOSED",true);return null;}
                    boolean delayed=p.scenario().startsWith("DELAYED_");
                    Instant resolve=delayed?now.plusSeconds(settings.simulationDelay):now;
                    repository.start(p.view().paymentId(),now,resolve);
                    if(delayed){repository.change(p,"UNKNOWN",false);return null;}
                }else if(work.resolveAt().isAfter(now))return null;
                boolean approved=p.scenario().endsWith("APPROVE");
                if(approved)repository.ledger(p,"DEBIT");
                p=repository.change(p,approved?"SUCCEEDED":"FAILED",false);
                events.completed(p);return null;
            });}catch(RuntimeException error){log.warn("Mô phỏng chưa hoàn tất; giữ transaction/work để phục hồi, loại lỗi={}",error.getClass().getSimpleName());}
        }
    }
    public void deliver(){
        for(String event:repository.dueNotifications()){
            String owner=UUID.randomUUID().toString();
            Notification notification=transactions.run(()->{
                Notification n=repository.notification(event,true);Instant now=repository.now();
                if(n.deliveredAt()!=null||n.review()||n.nextAt().isAfter(now)||(n.leaseUntil()!=null&&n.leaseUntil().isAfter(now)))return null;
                if(!now.isBefore(n.manualAt())){repository.notificationFailure(event,n.attempts(),now,true,"DELIVERY_REVIEW_THRESHOLD");return null;}
                repository.leaseNotification(event,owner,now.plus(settings.requestTimeout).plusSeconds(10));return n;
            });
            if(notification==null)continue;
            MDC.put("correlationId",notification.correlation());
            try{
                orders.callback(notification.orderId(),notification.eventId(),notification.payload(),notification.correlation());
                transactions.run(()->{Notification current=repository.notification(event,true);if(owner.equals(current.owner())&&current.deliveredAt()==null)repository.delivered(event);return null;});
            }catch(OrderClient.Failure failure){retry(event,owner,failure);}
            catch(RuntimeException failure){retry(event,owner,new OrderClient.Failure("DELIVERY_LOCAL_ERROR",true,0));}
            finally{MDC.remove("correlationId");}
        }
    }
    private void retry(String event,String owner,OrderClient.Failure failure){
        try{transactions.run(()->{
            Notification n=repository.notification(event,true);if(!owner.equals(n.owner())||n.deliveredAt()!=null)return null;
            Instant now=repository.now();int attempts=Math.addExact(n.attempts(),1);
            long backoff=attempts<=settings.backoff.size()?settings.backoff.get(attempts-1):settings.reconciliation;
            boolean review=!failure.retryable||!now.isBefore(n.manualAt());
            repository.notificationFailure(event,attempts,now.plusSeconds(Math.max(backoff,failure.retryAfter)),review,failure.code);
            if(review)log.warn("Callback cần rà soát thủ công; payload/eventId được giữ bền vững.");return null;
        });}catch(RuntimeException ignored){log.warn("Chưa ghi được retry callback; lease lưu bền sẽ hết hạn để phục hồi.");}
    }
}
