package com.distributedshop.payment.repository;

import com.distributedshop.payment.dto.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentRepository {
    public record Payment(PaymentView view, String scenario, String correlation) { }
    public record Work(Instant startedAt, Instant resolveAt) { }
    public record Idempotency(String hash, String owner, Instant until, Integer status, String body, String location) { }
    public record Notification(String eventId,String paymentId,String orderId,String correlation,String payload,int attempts,
                               Instant nextAt,Instant manualAt,String owner,Instant leaseUntil,Instant deliveredAt,boolean review) { }
    private final JdbcTemplate jdbc;
    public PaymentRepository(JdbcTemplate jdbc) { this.jdbc=jdbc; }
    public Instant now() { return Objects.requireNonNull(jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)",LocalDateTime.class)).toInstant(ZoneOffset.UTC); }
    public void lockOrder(String id) {
        jdbc.update("INSERT INTO payment_orders(order_id) VALUES (?) ON DUPLICATE KEY UPDATE order_id=payment_orders.order_id",id);
        jdbc.queryForObject("SELECT order_id FROM payment_orders WHERE order_id=? FOR UPDATE",String.class,id);
    }
    public Optional<Payment> byOrder(String id,boolean lock) {
        return jdbc.query("SELECT * FROM payments WHERE order_id=?"+(lock?" FOR UPDATE":""),(rs,n)->payment(rs),id).stream().findFirst();
    }
    public Optional<Payment> byId(String id) {
        return jdbc.query("SELECT * FROM payments WHERE payment_id=?",(rs,n)->payment(rs),id).stream().findFirst();
    }
    public Payment create(String orderId,String reservationId,Long amount,String scenario,String correlation,boolean tombstone) {
        String id=UUID.randomUUID().toString(); Instant now=now();
        jdbc.update("INSERT INTO payments(payment_id,order_id,reservation_id,amount,currency,status,closure_requested,simulation_scenario,correlation_id,created_at,updated_at,completed_at,version) VALUES (?,?,?,?,'VND',?,?,?,?,?,?,?,1)",
                id,orderId,reservationId,amount,tombstone?"CLOSED":"PENDING",tombstone,scenario,correlation,timestamp(now),timestamp(now),tombstone?timestamp(now):null);
        if(!tombstone) jdbc.update("INSERT INTO payment_work(payment_id,resolve_at) VALUES (?,?)",id,timestamp(now));
        return byOrder(orderId,false).orElseThrow();
    }
    public Payment change(Payment before,String status,boolean closure) {
        PaymentView view=before.view();
        if(view.status().equals(status)&&(!closure||view.closureRequested()))return before;
        boolean finalChange=!view.status().equals(status)&&Set.of("SUCCEEDED","FAILED","CLOSED","REFUNDED").contains(status);
        int affected=jdbc.update("UPDATE payments SET status=?,closure_requested=closure_requested OR ?,failure_code=?,completed_at=IF(?,UTC_TIMESTAMP(3),completed_at),updated_at=UTC_TIMESTAMP(3),version=version+1 WHERE payment_id=? AND version=?",
                status,closure,status.equals("FAILED")?"SIMULATED_DECLINE":null,finalChange,view.paymentId(),view.version());
        if(affected!=1)throw new IllegalStateException("Payment CAS thất bại dưới khóa.");
        return byOrder(view.orderId(),false).orElseThrow();
    }
    public Work work(String paymentId) {
        return jdbc.queryForObject("SELECT started_at,resolve_at FROM payment_work WHERE payment_id=? FOR UPDATE",
                (rs,n)->new Work(instant(rs,"started_at"),instant(rs,"resolve_at")),paymentId);
    }
    public void start(String id,Instant start,Instant resolve) {
        jdbc.update("UPDATE payment_work SET started_at=?,resolve_at=? WHERE payment_id=? AND started_at IS NULL",timestamp(start),timestamp(resolve),id);
    }
    public List<String> duePayments() {
        return jdbc.query("SELECT p.order_id FROM payments p JOIN payment_work w ON w.payment_id=p.payment_id WHERE p.status IN ('PENDING','UNKNOWN') AND w.resolve_at<=UTC_TIMESTAMP(3) ORDER BY w.resolve_at,p.order_id LIMIT 50",(rs,n)->rs.getString(1));
    }
    public void ledger(Payment p,String operation) {
        jdbc.update("INSERT INTO payment_ledger(payment_id,operation,amount,occurred_at) VALUES (?,?,?,UTC_TIMESTAMP(3))",p.view().paymentId(),operation,p.view().amount());
    }
    public void notification(Payment p,String type,String eventId,String payload,long manualSeconds) {
        Instant now=now();
        jdbc.update("INSERT INTO payment_notifications(event_id,payment_id,event_type,order_id,correlation_id,payload_json,next_attempt_at,first_unresolved_at,manual_review_at) VALUES (?,?,?,?,?,?,?,?,?)",
                eventId,p.view().paymentId(),type,p.view().orderId(),p.correlation(),payload,timestamp(now),timestamp(now),timestamp(now.plusSeconds(manualSeconds)));
    }
    public List<String> dueNotifications() {
        return jdbc.query("SELECT event_id FROM payment_notifications WHERE delivered_at IS NULL AND review_required=FALSE AND next_attempt_at<=UTC_TIMESTAMP(3) AND (lease_until IS NULL OR lease_until<=UTC_TIMESTAMP(3)) ORDER BY next_attempt_at,event_id LIMIT 50",(rs,n)->rs.getString(1));
    }
    public Notification notification(String id,boolean lock) {
        return jdbc.queryForObject("SELECT * FROM payment_notifications WHERE event_id=?"+(lock?" FOR UPDATE":""),(rs,n)->new Notification(
                rs.getString("event_id"),rs.getString("payment_id"),rs.getString("order_id"),rs.getString("correlation_id"),rs.getString("payload_json"),rs.getInt("attempt_count"),
                instant(rs,"next_attempt_at"),instant(rs,"manual_review_at"),rs.getString("lease_owner"),instant(rs,"lease_until"),instant(rs,"delivered_at"),rs.getBoolean("review_required")),id);
    }
    public void leaseNotification(String id,String owner,Instant until) {
        jdbc.update("UPDATE payment_notifications SET lease_owner=?,lease_until=? WHERE event_id=?",owner,timestamp(until),id);
    }
    public void delivered(String id) {
        jdbc.update("UPDATE payment_notifications SET delivered_at=UTC_TIMESTAMP(3),lease_owner=NULL,lease_until=NULL,last_error=NULL WHERE event_id=?",id);
    }
    public void notificationFailure(String id,int attempts,Instant next,boolean manual,String code) {
        jdbc.update("UPDATE payment_notifications SET attempt_count=?,next_attempt_at=?,review_required=?,last_error=?,lease_owner=NULL,lease_until=NULL WHERE event_id=?",
                attempts,timestamp(next),manual,code,id);
    }
    public Idempotency idempotency(String principal,String route,String key,String hash) {
        jdbc.update("INSERT INTO api_idempotency(caller_principal,route,idempotency_key,request_hash) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE idempotency_key=api_idempotency.idempotency_key",principal,route,key,hash);
        return jdbc.queryForObject("SELECT * FROM api_idempotency WHERE caller_principal=? AND route=? AND idempotency_key=? AND http_method='POST' FOR UPDATE",
                (rs,n)->new Idempotency(rs.getString("request_hash"),rs.getString("claim_owner"),instant(rs,"claim_until"),rs.getObject("status_code",Integer.class),rs.getString("response_json"),rs.getString("location")),principal,route,key);
    }
    public void claim(String principal,String route,String key,String owner,Instant until) {
        jdbc.update("UPDATE api_idempotency SET claim_owner=?,claim_until=? WHERE caller_principal=? AND route=? AND idempotency_key=? AND http_method='POST'",owner,timestamp(until),principal,route,key);
    }
    public void saveResponse(String principal,String route,String key,int status,String body,String location) {
        jdbc.update("UPDATE api_idempotency SET status_code=?,response_json=?,location=?,claim_owner=NULL,claim_until=NULL WHERE caller_principal=? AND route=? AND idempotency_key=? AND http_method='POST'",status,body,location,principal,route,key);
    }
    private static Payment payment(ResultSet rs)throws SQLException {
        PaymentView view=new PaymentView(rs.getString("payment_id"),rs.getString("order_id"),rs.getString("reservation_id"),rs.getString("status"),rs.getObject("amount",Long.class),
                rs.getString("currency"),rs.getBoolean("closure_requested"),rs.getString("failure_code"),formatted(rs,"created_at"),formatted(rs,"updated_at"),formatted(rs,"completed_at"),rs.getLong("version"));
        return new Payment(view,rs.getString("simulation_scenario"),rs.getString("correlation_id"));
    }
    private static String formatted(ResultSet rs,String name)throws SQLException { Instant value=instant(rs,name);return value==null?null:UtcTimestamp.format(value); }
    private static Instant instant(ResultSet rs,String field)throws SQLException { LocalDateTime value=rs.getObject(field,LocalDateTime.class);return value==null?null:value.toInstant(ZoneOffset.UTC); }
    private static Timestamp timestamp(Instant instant){return instant==null?null:Timestamp.from(instant);}
}
