package com.distributedshop.inventory.repository;

import com.distributedshop.inventory.dto.InventoryRequests.Item;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class InventoryRepository {
    public record Stock(String productId, int onHand, int reserved, long version) {
        public int available() { return onHand - reserved; }
    }
    public record Reservation(String id, String orderId, String status, String fingerprint, Instant expiresAt,
                              String failureCode, Instant createdAt, Instant updatedAt, long version) { }
    public record SavedResponse(String hash, Integer status, String body, String location) { }
    private final JdbcTemplate jdbc;
    public InventoryRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public Instant now() {
        return Objects.requireNonNull(jdbc.queryForObject("SELECT UTC_TIMESTAMP(3)", LocalDateTime.class)).toInstant(ZoneOffset.UTC);
    }
    public void lockOrder(String orderId) {
        jdbc.update("INSERT INTO inventory_orders(order_id) VALUES (?) ON DUPLICATE KEY UPDATE order_id=inventory_orders.order_id", orderId);
        jdbc.queryForObject("SELECT order_id FROM inventory_orders WHERE order_id=? FOR UPDATE", String.class, orderId);
    }
    public Optional<Reservation> byOrder(String orderId, boolean lock) {
        return jdbc.query("SELECT * FROM reservations WHERE order_id=?" + (lock ? " FOR UPDATE" : ""),
                (rs, n) -> reservation(rs), orderId).stream().findFirst();
    }
    public Optional<String> orderByReservation(String id) {
        return jdbc.query("SELECT order_id FROM reservations WHERE reservation_id=?", (rs, n) -> rs.getString(1), id)
                .stream().findFirst();
    }
    public List<Item> items(String id) {
        return jdbc.query("SELECT product_id, quantity FROM reservation_items WHERE reservation_id=? ORDER BY product_id",
                (rs, n) -> new Item(rs.getString(1), rs.getInt(2)), id);
    }
    public List<Stock> stocks(List<Item> items, boolean lock) {
        if (!lock) {
            String placeholders = String.join(",", Collections.nCopies(items.size(), "?"));
            return jdbc.query("SELECT * FROM inventory_stock WHERE product_id IN (" + placeholders + ") ORDER BY product_id",
                    (rs, n) -> stock(rs), items.stream().map(Item::productId).toArray());
        }
        List<Stock> result = new ArrayList<>();
        // Explicit point locks in canonical order; no dependency on an optimizer's IN-list lock order.
        for (Item item : items.stream().sorted(Comparator.comparing(Item::productId)).toList()) {
            result.addAll(jdbc.query("SELECT * FROM inventory_stock WHERE product_id=? FOR UPDATE",
                    (rs, n) -> stock(rs), item.productId()));
        }
        return result;
    }
    public void stock(Stock before, int onHand, int reserved) {
        if (onHand < 0 || reserved < 0 || reserved > onHand) throw new IllegalStateException("Bất biến tồn kho bị vi phạm.");
        int changed = jdbc.update("UPDATE inventory_stock SET on_hand_quantity=?, reserved_quantity=?, version=version+1 WHERE product_id=? AND version=?",
                onHand, reserved, before.productId(), before.version());
        if (changed != 1) throw new IllegalStateException("Không cập nhật được dòng tồn đã khóa.");
    }
    public Reservation create(String orderId, String status, String fingerprint, List<Item> items, Instant expiresAt, Instant now) {
        String id = UUID.randomUUID().toString();
        String failure = status.equals("REJECTED") ? "INSUFFICIENT_STOCK" : null;
        jdbc.update("INSERT INTO reservations(reservation_id,order_id,status,request_fingerprint,expires_at,failure_code,created_at,updated_at,version) VALUES (?,?,?,?,?,?,?,?,1)",
                id, orderId, status, fingerprint, timestamp(expiresAt), failure, timestamp(now), timestamp(now));
        for (Item item : items) jdbc.update("INSERT INTO reservation_items(reservation_id,product_id,quantity) VALUES (?,?,?)",
                id, item.productId(), item.quantity());
        return new Reservation(id, orderId, status, fingerprint, expiresAt, failure, now, now, 1);
    }
    public Reservation transition(Reservation before, String status, Instant now) {
        int changed = jdbc.update("UPDATE reservations SET status=?,updated_at=?,version=version+1 WHERE reservation_id=? AND version=?",
                status, timestamp(now), before.id(), before.version());
        if (changed != 1) throw new IllegalStateException("Không cập nhật được reservation đã khóa.");
        return new Reservation(before.id(), before.orderId(), status, before.fingerprint(), before.expiresAt(),
                before.failureCode(), before.createdAt(), now, before.version() + 1);
    }
    public SavedResponse claim(String principal, String route, String key, String hash) {
        jdbc.update("INSERT INTO idempotency_records(caller_principal,http_method,route,idempotency_key,request_hash,created_at) VALUES (?,'POST',?,?,?,UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE idempotency_key=idempotency_records.idempotency_key",
                principal, route, key, hash);
        return jdbc.queryForObject("SELECT request_hash,status_code,response_json,location FROM idempotency_records WHERE caller_principal=? AND http_method='POST' AND route=? AND idempotency_key=? FOR UPDATE",
                (rs, n) -> new SavedResponse(rs.getString(1), rs.getObject(2, Integer.class), rs.getString(3), rs.getString(4)), principal, route, key);
    }
    public void saveResponse(String principal, String route, String key, int status, String body, String location) {
        jdbc.update("UPDATE idempotency_records SET status_code=?,response_json=?,location=? WHERE caller_principal=? AND http_method='POST' AND route=? AND idempotency_key=?",
                status, body, location, principal, route, key);
    }
    public List<String> dueIds(int limit) {
        return jdbc.query("SELECT reservation_id FROM reservations WHERE status='ACTIVE' AND expires_at<=UTC_TIMESTAMP(3) ORDER BY expires_at,order_id LIMIT ?",
                (rs, n) -> rs.getString(1), limit);
    }
    private static Stock stock(ResultSet rs) throws SQLException {
        return new Stock(rs.getString("product_id"), rs.getInt("on_hand_quantity"), rs.getInt("reserved_quantity"), rs.getLong("version"));
    }
    private static Reservation reservation(ResultSet rs) throws SQLException {
        return new Reservation(rs.getString("reservation_id"), rs.getString("order_id"), rs.getString("status"),
                rs.getString("request_fingerprint"), instant(rs, "expires_at"), rs.getString("failure_code"),
                instant(rs, "created_at"), instant(rs, "updated_at"), rs.getLong("version"));
    }
    private static Instant instant(ResultSet rs, String field) throws SQLException {
        LocalDateTime value = rs.getObject(field, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
    private static Timestamp timestamp(Instant value) { return value == null ? null : Timestamp.from(value); }
}
