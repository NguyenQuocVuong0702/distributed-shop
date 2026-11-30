package com.distributedshop.order.repository;

import com.distributedshop.order.dto.*;
import com.distributedshop.order.dto.OrderRequests.Scenario;
import com.distributedshop.order.service.OrderState;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OrderRepository {
    public record Header(String id, String customerId, OrderState state, Scenario scenario, long total, Instant pricedAt,
                         String reservationId, String paymentId, boolean cancelled, String failure, String correlation,
                         Instant createdAt, Instant updatedAt, long version) { }
    public record Progress(String phase, int attempts, Instant nextAt, Instant unresolvedSince, Instant manualAt,
                           String resumeState, String error, String owner, Instant leaseUntil) { }
    public record Idempotency(String hash, String owner, Instant until, Integer status, String body, String location) { }
    public record Action(String action, String key, String route, String body) { }
    private final JdbcTemplate jdbc;
    public OrderRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public Instant now() { return Objects.requireNonNull(jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)", LocalDateTime.class)).toInstant(ZoneOffset.UTC); }
    public Optional<Header> find(String id, boolean lock) {
        return jdbc.query("SELECT * FROM orders WHERE order_id=?" + (lock ? " FOR UPDATE" : ""), (rs, n) -> header(rs), id).stream().findFirst();
    }
    public OrderView view(Header h) {
        var lines = jdbc.query("SELECT * FROM order_items WHERE order_id=? ORDER BY product_id", (rs, n) ->
                new OrderView.Line(rs.getString("product_id"), rs.getString("product_name"), rs.getInt("quantity"),
                        rs.getLong("unit_price"), rs.getLong("line_amount"), rs.getLong("price_version")), h.id());
        return new OrderView(h.id(), h.customerId(), h.state().name(), lines, "VND", h.total(), UtcTimestamp.format(h.pricedAt()),
                h.reservationId(), h.paymentId(), h.cancelled(), h.failure(), UtcTimestamp.format(h.createdAt()), UtcTimestamp.format(h.updatedAt()), h.version());
    }
    public Header create(String customerId, Scenario scenario, String correlation, List<OrderView.Line> items, long total,
                         Instant pricedAt, long manualSeconds) {
        String id = UUID.randomUUID().toString();
        Instant now = now();
        jdbc.update("INSERT INTO orders(order_id,customer_id,status,simulation_scenario,currency,total_amount,priced_at,correlation_id,created_at,updated_at,version) VALUES (?,?,'PENDING',?,'VND',?,?,?,?,?,1)",
                id, customerId, scenario.name(), total, timestamp(pricedAt), correlation, timestamp(now), timestamp(now));
        for (OrderView.Line line : items) jdbc.update("INSERT INTO order_items(order_id,product_id,product_name,quantity,unit_price,line_amount,price_version) VALUES (?,?,?,?,?,?,?)",
                id, line.productId(), line.productName(), line.quantity(), line.unitPrice(), line.lineAmount(), line.priceVersion());
        jdbc.update("INSERT INTO order_progress(order_id,next_action,next_attempt_at,unresolved_since,manual_review_at) VALUES (?,'RESERVE',?,?,?)",
                id, timestamp(now), timestamp(now), timestamp(now.plusSeconds(manualSeconds)));
        return find(id, false).orElseThrow();
    }
    public Header change(Header before, OrderState target, String reservation, String payment, boolean cancellation, String failure) {
        if (!before.state().permits(target)) throw new IllegalStateException("Chuyển trạng thái Order không hợp lệ.");
        int changed = jdbc.update("UPDATE orders SET status=?,reservation_id=COALESCE(reservation_id,?),payment_id=COALESCE(payment_id,?),cancellation_requested=cancellation_requested OR ?,failure_code=COALESCE(failure_code,?),updated_at=UTC_TIMESTAMP(3),version=version+1 WHERE order_id=? AND version=? AND status=?",
                target.name(), reservation, payment, cancellation, failure, before.id(), before.version(), before.state().name());
        if (changed != 1) throw new IllegalStateException("CAS Order thất bại trong transaction.");
        return find(before.id(), false).orElseThrow();
    }
    public ApiResponse<List<OrderView>> list(String customerId, int page, int size, OrderState status) {
        String predicate = "customer_id=?" + (status == null ? "" : " AND status=?");
        List<Object> args = new ArrayList<>(List.of(customerId));
        if (status != null) args.add(status.name());
        long count = Objects.requireNonNull(jdbc.queryForObject("SELECT COUNT(*) FROM orders WHERE " + predicate, Long.class, args.toArray()));
        args.add(size); args.add((long)page * size);
        List<OrderView> rows = jdbc.query("SELECT * FROM orders WHERE " + predicate + " ORDER BY created_at DESC,order_id DESC LIMIT ? OFFSET ?",
                (rs, n) -> header(rs), args.toArray()).stream().map(this::view).toList();
        return new ApiResponse<>(rows, new ApiResponse.PageMeta(page, size, count, (int)Math.min(Integer.MAX_VALUE, (count + size - 1) / size)));
    }
    public Progress progress(String id, boolean lock) {
        return jdbc.queryForObject("SELECT * FROM order_progress WHERE order_id=?" + (lock ? " FOR UPDATE" : ""), (rs, n) ->
                new Progress(rs.getString("next_action"), rs.getInt("attempt_count"), instant(rs, "next_attempt_at"),
                        instant(rs, "unresolved_since"), instant(rs, "manual_review_at"), rs.getString("resume_state"),
                        rs.getString("last_error"), rs.getString("lease_owner"), instant(rs, "lease_until")), id);
    }
    public void lease(String id, String owner, Instant until) {
        jdbc.update("UPDATE order_progress SET lease_owner=?,lease_until=? WHERE order_id=?", owner, timestamp(until), id);
    }
    public void schedule(String id, String phase, int attempts, Instant next, String error, boolean terminal) {
        jdbc.update("UPDATE order_progress SET next_action=?,attempt_count=?,next_attempt_at=?,last_error=?,lease_owner=NULL,lease_until=NULL,unresolved_since=IF(?,NULL,unresolved_since),manual_review_at=IF(?,NULL,manual_review_at) WHERE order_id=?",
                phase, attempts, timestamp(next), error, terminal, terminal, id);
    }
    public void manual(Header h) {
        change(h, OrderState.MANUAL_REVIEW, null, null, false, null);
        jdbc.update("UPDATE order_progress SET resume_state=?,next_action='NONE',lease_owner=NULL,lease_until=NULL WHERE order_id=?", h.state().name(), h.id());
    }
    public List<String> due() {
        return jdbc.query("SELECT p.order_id FROM order_progress p JOIN orders o ON o.order_id=p.order_id WHERE o.status NOT IN ('MANUAL_REVIEW','CONFIRMED','REJECTED','CANCELLED') AND p.next_attempt_at<=UTC_TIMESTAMP(3) AND (p.lease_until IS NULL OR p.lease_until<=UTC_TIMESTAMP(3)) ORDER BY p.next_attempt_at,p.order_id LIMIT 20",
                (rs, n) -> rs.getString(1));
    }
    public Action ensureAction(String id, String action, String route, String body) {
        String key = "order-" + id + "-" + action.toLowerCase(Locale.ROOT);
        jdbc.update("INSERT INTO order_actions(order_id,action,action_key,route,request_json,prepared_at) VALUES (?,?,?,?,?,UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE action=order_actions.action",
                id, action, key, route, body);
        Action stored = jdbc.queryForObject("SELECT action,action_key,route,request_json FROM order_actions WHERE order_id=? AND action=?",
                (rs, n) -> new Action(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)), id, action);
        if (!stored.route().equals(route) || !stored.body().equals(body)) throw new IllegalStateException("Không được thay request snapshot của action.");
        return stored;
    }
    public void sent(String id, String action) { jdbc.update("UPDATE order_actions SET last_sent_at=UTC_TIMESTAMP(3) WHERE order_id=? AND action=?", id, action); }
    public void actionResult(String id, String action, int status, String json) {
        jdbc.update("UPDATE order_actions SET response_status=?,response_json=? WHERE order_id=? AND action=?", status, json, id, action);
    }
    public Idempotency idempotency(String principal, String route, String key, String hash) {
        jdbc.update("INSERT INTO api_idempotency(caller_principal,route,idempotency_key,request_hash) VALUES (?,?,?,?) ON DUPLICATE KEY UPDATE idempotency_key=api_idempotency.idempotency_key", principal, route, key, hash);
        return jdbc.queryForObject("SELECT * FROM api_idempotency WHERE caller_principal=? AND route=? AND idempotency_key=? AND http_method='POST' FOR UPDATE",
                (rs, n) -> new Idempotency(rs.getString("request_hash"), rs.getString("claim_owner"), instant(rs, "claim_until"),
                        rs.getObject("status_code", Integer.class), rs.getString("response_json"), rs.getString("location")), principal, route, key);
    }
    public void claim(String principal, String route, String key, String owner, Instant until) {
        jdbc.update("UPDATE api_idempotency SET claim_owner=?,claim_until=? WHERE caller_principal=? AND route=? AND idempotency_key=? AND http_method='POST'",
                owner, timestamp(until), principal, route, key);
    }
    public void saveResponse(String principal, String route, String key, int status, String body, String location) {
        jdbc.update("UPDATE api_idempotency SET status_code=?,response_json=?,location=?,claim_owner=NULL,claim_until=NULL WHERE caller_principal=? AND route=? AND idempotency_key=? AND http_method='POST'", status, body, location, principal, route, key);
    }
    public boolean inbox(String eventId, String orderId, String type, String hash, String body) {
        jdbc.update("INSERT INTO payment_inbox(event_id,order_id,event_type,payload_hash,payload_json,received_at) VALUES (?,?,?,?,?,UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE event_id=payment_inbox.event_id", eventId, orderId, type, hash, body);
        String existing = jdbc.queryForObject("SELECT payload_hash FROM payment_inbox WHERE event_id=?", String.class, eventId);
        return hash.equals(existing);
    }
    public void wake(String id) {
        jdbc.update("UPDATE order_progress SET next_attempt_at=LEAST(next_attempt_at,UTC_TIMESTAMP(3)) WHERE order_id=? AND lease_owner IS NULL", id);
    }
    public void error(String id, String code) { jdbc.update("UPDATE order_progress SET last_error=? WHERE order_id=?", code, id); }
    private static Header header(ResultSet rs) throws SQLException {
        return new Header(rs.getString("order_id"), rs.getString("customer_id"), OrderState.valueOf(rs.getString("status")),
                Scenario.valueOf(rs.getString("simulation_scenario")), rs.getLong("total_amount"), instant(rs, "priced_at"),
                rs.getString("reservation_id"), rs.getString("payment_id"), rs.getBoolean("cancellation_requested"),
                rs.getString("failure_code"), rs.getString("correlation_id"), instant(rs, "created_at"), instant(rs, "updated_at"), rs.getLong("version"));
    }
    private static Instant instant(ResultSet rs, String field) throws SQLException {
        LocalDateTime value = rs.getObject(field, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
    private static Timestamp timestamp(Instant instant) { return instant == null ? null : Timestamp.from(instant); }
}
