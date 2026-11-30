package com.distributedshop.payment.service;

import com.distributedshop.payment.config.*;
import com.distributedshop.payment.dto.*;
import com.distributedshop.payment.dto.PaymentRequests.*;
import com.distributedshop.payment.exception.ApiException;
import com.distributedshop.payment.repository.PaymentRepository;
import com.distributedshop.payment.repository.PaymentRepository.*;
import com.distributedshop.payment.security.TokenRegistry;
import java.time.Clock;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class PaymentService {
    public record Context(String principal,String correlation) { }
    public record Outcome(int status,String body,String location,boolean replayed) { }
    private record Claim(String owner,Outcome early) { }
    private final PaymentRepository repository; private final LocalTransactions transactions;
    private final OrderClient orders; private final PaymentSettings settings; private final PaymentEvents events;
    private final JsonMapper mapper; private final Clock clock;
    public PaymentService(PaymentRepository repository,LocalTransactions transactions,OrderClient orders,PaymentSettings settings,PaymentEvents events,JsonMapper mapper,Clock clock){
        this.repository=repository;this.transactions=transactions;this.orders=orders;this.settings=settings;this.events=events;this.mapper=mapper;this.clock=clock;
    }
    public Outcome create(Context context,String route,String key,Create request){
        String hash=hash(request);
        Claim claim=transactions.run(()->{
            Claim claimed=claim(context,route,key,hash);
            if(claimed.early()!=null)return claimed;
            repository.lockOrder(request.orderId());
            Payment existing=repository.byOrder(request.orderId(),true).orElse(null);
            if(existing==null)return claimed;
            Outcome result=business(context,existing,request);save(context,route,key,result);
            return new Claim(null,result);
        });
        if(claim.early()!=null)return claim.early();
        OrderClient.Context authoritative;
        try{authoritative=orders.context(request.orderId(),context.correlation());}
        catch(ApiException error){
            return transactions.run(()->{
                requireClaim(context,route,key,hash,claim.owner());
                repository.lockOrder(request.orderId());
                Payment existing=repository.byOrder(request.orderId(),true).orElse(null);
                if(existing!=null){Outcome result=business(context,existing,request);save(context,route,key,result);return result;}
                Outcome result=failure(context,error.status(),error.code(),error.getMessage());
                if(error.status()>=500)repository.claim(context.principal(),route,key,null,null);else save(context,route,key,result);
                return result;
            });
        }
        return transactions.run(()->{
            requireClaim(context,route,key,hash,claim.owner());
            repository.lockOrder(request.orderId());
            Payment existing=repository.byOrder(request.orderId(),true).orElse(null);
            Outcome result;
            if(existing!=null)result=business(context,existing,request);
            else if(!authoritative.paymentAllowed())result=failure(context,422,"ORDER_NOT_PAYABLE","Order hiện không cho phép thanh toán.");
            else if(!request.reservationId().equals(authoritative.reservationId()))result=failure(context,422,"RESERVATION_MISMATCH","Reservation không khớp Order.");
            else if(!request.expectedAmount().equals(authoritative.totalAmount()))result=failure(context,422,"AMOUNT_MISMATCH","Số tiền không khớp snapshot của Order.");
            else{
                Payment created=repository.create(request.orderId(),request.reservationId(),authoritative.totalAmount(),authoritative.simulationScenario(),context.correlation(),false);
                result=success(202,created,true);
            }
            save(context,route,key,result);return result;
        });
    }
    public PaymentView get(String id,boolean byOrder){
        return (byOrder?repository.byOrder(id,false):repository.byId(id)).orElseThrow(PaymentService::notFound).view();
    }
    public Outcome close(Context context,String route,String key,Closure request){
        return synchronous(context,route,key,request,()->{
            repository.lockOrder(request.orderId());
            Payment p=repository.byOrder(request.orderId(),true).orElse(null);
            if(p==null)return success(200,repository.create(request.orderId(),null,null,null,context.correlation(),true),false);
            String target=p.view().status();
            if(target.equals("PENDING")&&repository.work(p.view().paymentId()).startedAt()==null)target="CLOSED";
            p=repository.change(p,target,true);
            boolean unresolved=Set.of("PENDING","UNKNOWN").contains(p.view().status());
            return success(unresolved?202:200,p,unresolved);
        });
    }
    public Outcome refund(Context context,String route,String key,String id,Refund request){
        return synchronous(context,route,key,request,()->{
            Payment found=repository.byId(id).orElseThrow(PaymentService::notFound);
            repository.lockOrder(found.view().orderId());
            Payment p=repository.byOrder(found.view().orderId(),true).orElseThrow(PaymentService::notFound);
            if(!p.view().orderId().equals(request.orderId())||!p.view().closureRequested())return failure(context,409,"PAYMENT_STATE_CONFLICT","Không đủ điều kiện refund.");
            if(p.view().status().equals("REFUNDED"))return success(200,p,false);
            if(!p.view().status().equals("SUCCEEDED"))return failure(context,409,"PAYMENT_STATE_CONFLICT","Chỉ refund payment đã SUCCEEDED sau closure.");
            repository.ledger(p,"REFUND");
            p=repository.change(p,"REFUNDED",false);events.completed(p);
            return success(200,p,false);
        });
    }
    private Outcome business(Context context,Payment p,Create request){
        if(p.view().closureRequested())return failure(context,409,"PAYMENT_CLOSED","Order đã được đóng khả năng charge.");
        if(!Objects.equals(p.view().reservationId(),request.reservationId())||!Objects.equals(p.view().amount(),request.expectedAmount())||!p.view().currency().equals(request.currency()))
            return failure(context,409,"BUSINESS_KEY_CONFLICT","Order đã có payment với snapshot khác.");
        return success(200,p,false);
    }
    private Outcome synchronous(Context context,String route,String key,Object payload,Supplier<Outcome> work){
        return transactions.run(()->{
            Claim claim=claim(context,route,key,hash(payload));if(claim.early()!=null)return claim.early();
            Outcome result;
            try{result=work.get();}catch(ApiException error){result=failure(context,error.status(),error.code(),error.getMessage());}
            save(context,route,key,result);return result;
        });
    }
    private Claim claim(Context context,String route,String key,String hash){
        Idempotency saved=repository.idempotency(context.principal(),route,key,hash);
        if(!saved.hash().equals(hash))throw new ApiException(409,"IDEMPOTENCY_KEY_REUSED","Key đã dùng với payload khác.");
        if(saved.status()!=null)return new Claim(null,new Outcome(saved.status(),saved.body(),saved.location(),true));
        if(saved.owner()!=null&&saved.until()!=null&&saved.until().isAfter(repository.now()))throw inProgress();
        String owner=UUID.randomUUID().toString();repository.claim(context.principal(),route,key,owner,repository.now().plus(settings.requestTimeout).plusSeconds(10));
        return new Claim(owner,null);
    }
    private void requireClaim(Context context,String route,String key,String hash,String owner){
        Idempotency saved=repository.idempotency(context.principal(),route,key,hash);
        if(!Objects.equals(owner,saved.owner())||saved.status()!=null)throw inProgress();
    }
    private void save(Context context,String route,String key,Outcome result){repository.saveResponse(context.principal(),route,key,result.status(),result.body(),result.location());}
    private String hash(Object value){return HexFormat.of().formatHex(TokenRegistry.sha256(mapper.writeValueAsString(value)));}
    private Outcome success(int status,Payment p,boolean location){return new Outcome(status,mapper.writeValueAsString(ApiResponse.of(p.view())),location?"/internal/v1/payments/"+p.view().paymentId():null,false);}
    private Outcome failure(Context context,int status,String code,String message){
        return new Outcome(status,mapper.writeValueAsString(new ErrorResponse(new ErrorResponse.ErrorBody(code,message,List.of(),UtcTimestamp.format(clock.instant()),context.correlation()))),null,false);
    }
    private static ApiException notFound(){return new ApiException(404,"PAYMENT_NOT_FOUND","Không tìm thấy payment.");}
    private static ApiException inProgress(){return new ApiException(409,"REQUEST_IN_PROGRESS","Yêu cầu cùng key đang xử lý; retry sau ít nhất một giây.");}
}
