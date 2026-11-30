package com.distributedshop.inventory.service;

import com.distributedshop.inventory.dto.*;
import com.distributedshop.inventory.dto.InventoryRequests.*;
import com.distributedshop.inventory.exception.ApiException;
import com.distributedshop.inventory.repository.InventoryRepository;
import com.distributedshop.inventory.repository.InventoryRepository.*;
import com.distributedshop.inventory.security.TokenRegistry;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

@Service
public class InventoryService {
    public record Context(String principal, String correlationId) { }
    public record Outcome(int status, String body, String location, boolean replayed) { }
    public record AvailabilityLine(String productId, int requestedQuantity, int availableQuantity, boolean sufficient) { }
    public record AvailabilityView(List<AvailabilityLine> items, String checkedAt) { }
    private final InventoryRepository repository;
    private final TransactionTemplate transactions;
    private final JsonMapper mapper;
    private final Clock clock;
    private final long ttl;

    public InventoryService(InventoryRepository repository, PlatformTransactionManager manager, JsonMapper mapper, Clock clock,
                            @Value("${RESERVATION_TTL_SECONDS:300}") long ttl) {
        if (ttl <= 0 || ttl > 315360000L) throw new IllegalStateException("RESERVATION_TTL_SECONDS phải dương và nằm trong miền DATETIME.");
        this.repository = repository; this.mapper = mapper; this.clock = clock; this.ttl = ttl;
        transactions = new TransactionTemplate(manager);
        transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        transactions.setTimeout(30);
    }
    public AvailabilityView availability(List<Item> input) {
        List<Item> items = canonical(input);
        return transactions.execute(tx -> {
            Map<String, Stock> stocks = requireStocks(items, false);
            List<AvailabilityLine> lines = input.stream().map(i -> {
                int available = stocks.get(i.productId()).available();
                return new AvailabilityLine(i.productId(), i.quantity(), available, available >= i.quantity());
            }).toList();
            return new AvailabilityView(lines, UtcTimestamp.format(repository.now()));
        });
    }
    public Outcome reserve(Context context, String route, String key, Reserve request) {
        Reserve normalized = new Reserve(request.orderId(), canonical(request.items()));
        return mutate(context, route, key, normalized, () -> {
            repository.lockOrder(request.orderId());
            String fingerprint = hash(normalized.items());
            Optional<Reservation> existing = repository.byOrder(request.orderId(), true);
            if (existing.isPresent()) {
                Reservation current = expire(existing.get());
                if (Set.of("RELEASED", "EXPIRED", "RETURNED").contains(current.status())) {
                    return failure(context, 409, "RESERVATION_CLOSED", "Reservation của order đã đóng.");
                }
                if (!fingerprint.equals(current.fingerprint())) {
                    return failure(context, 409, "BUSINESS_KEY_CONFLICT", "Order đã được dùng với items khác.");
                }
                return current.status().equals("REJECTED") ? insufficient(context, current) : success(200, current, null);
            }
            Map<String, Stock> stocks = requireStocks(normalized.items(), true);
            Instant now = repository.now();
            if (normalized.items().stream().anyMatch(i -> stocks.get(i.productId()).available() < i.quantity())) {
                return insufficient(context, repository.create(request.orderId(), "REJECTED", fingerprint, normalized.items(), null, now));
            }
            for (Item item : normalized.items()) {
                Stock stock = stocks.get(item.productId());
                repository.stock(stock, stock.onHand(), Math.addExact(stock.reserved(), item.quantity()));
            }
            Reservation created = repository.create(request.orderId(), "ACTIVE", fingerprint, normalized.items(), now.plusSeconds(ttl), now);
            return success(201, created, "/internal/v1/inventory/reservations/" + created.id());
        });
    }
    public Outcome release(Context context, String route, String key, String orderId, Release request) {
        return mutate(context, route, key, request, () -> {
            repository.lockOrder(orderId);
            Reservation current = repository.byOrder(orderId, true).orElse(null);
            if (current == null) return success(200, repository.create(orderId, "RELEASED", null, List.of(), null, repository.now()), null);
            current = expire(current);
            if (current.status().equals("CONFIRMED")) return stateConflict(context);
            if (current.status().equals("ACTIVE")) current = changeStock(current, "RELEASED");
            return success(200, current, null);
        });
    }
    public Outcome confirm(Context context, String route, String key, String id, Confirm request) {
        return mutate(context, route, key, request, () -> {
            Reservation current = lockedById(id);
            if (!current.orderId().equals(request.orderId())) return mismatch(context);
            current = expire(current);
            if (current.status().equals("EXPIRED")) return failure(context, 409, "RESERVATION_EXPIRED", "Reservation đã hết hạn.");
            if (current.status().equals("ACTIVE")) {
                // expire() has locked all stock rows and checked the database deadline immediately before this action.
                current = changeStock(current, "CONFIRMED");
                if (current.status().equals("EXPIRED")) return failure(context, 409, "RESERVATION_EXPIRED", "Reservation đã hết hạn.");
            } else if (!current.status().equals("CONFIRMED")) return stateConflict(context);
            return success(200, current, null);
        });
    }
    public Outcome returns(Context context, String route, String key, String id, Return request) {
        return mutate(context, route, key, request, () -> {
            Reservation current = lockedById(id);
            if (!current.orderId().equals(request.orderId())) return mismatch(context);
            current = expire(current);
            if (current.status().equals("CONFIRMED")) current = changeStock(current, "RETURNED");
            else if (!current.status().equals("RETURNED")) return stateConflict(context);
            return success(200, current, null);
        });
    }
    public ReservationView get(String id, boolean byOrder) {
        return transactions.execute(tx -> {
            Reservation current;
            if (byOrder) {
                repository.lockOrder(id);
                current = repository.byOrder(id, true).orElseThrow(InventoryService::notFound);
            } else current = lockedById(id);
            return view(expire(current));
        });
    }
    public void expireDue() {
        for (String id : repository.dueIds(100)) {
            transactions.executeWithoutResult(tx -> expire(lockedById(id)));
        }
    }
    private Outcome mutate(Context context, String route, String key, Object canonicalRequest, Supplier<Outcome> action) {
        try {
            return transactions.execute(tx -> {
                String hash = hash(canonicalRequest);
                SavedResponse saved = repository.claim(context.principal(), route, key, hash);
                if (!hash.equals(saved.hash())) return failure(context, 409, "IDEMPOTENCY_KEY_REUSED", "Key đã được dùng với payload khác.");
                if (saved.status() != null) return new Outcome(saved.status(), saved.body(), saved.location(), true);
                Outcome result;
                try { result = action.get(); }
                catch (ApiException e) { result = failure(context, e.status(), e.code(), e.getMessage()); }
                if (result.status() >= 500) throw new IllegalStateException("Không lưu lỗi kỹ thuật vào idempotency.");
                repository.saveResponse(context.principal(), route, key, result.status(), result.body(), result.location());
                return result;
            });
        } catch (CannotAcquireLockException e) {
            return failure(context, 409, "REQUEST_IN_PROGRESS", "Đang có transaction cạnh tranh; thử lại cùng key.");
        }
    }
    private Reservation lockedById(String id) {
        String orderId = repository.orderByReservation(id).orElseThrow(InventoryService::notFound);
        repository.lockOrder(orderId);
        return repository.byOrder(orderId, true).orElseThrow(InventoryService::notFound);
    }
    private Reservation expire(Reservation reservation) {
        if (!reservation.status().equals("ACTIVE")) return reservation;
        repository.stocks(repository.items(reservation.id()), true);
        if (!repository.now().isBefore(reservation.expiresAt())) return changeStock(reservation, "EXPIRED");
        return reservation;
    }
    private Reservation changeStock(Reservation reservation, String target) {
        List<Item> items = repository.items(reservation.id());
        Map<String, Stock> stocks = requireStocks(items, true);
        Instant now = repository.now();
        // Recheck after acquiring stock locks; waiting for another order must not extend the TTL.
        if (reservation.status().equals("ACTIVE") && !now.isBefore(reservation.expiresAt())) target = "EXPIRED";
        for (Item item : items) {
            Stock stock = stocks.get(item.productId());
            int onHand = stock.onHand(), reserved = stock.reserved();
            if (target.equals("RETURNED")) onHand = Math.addExact(onHand, item.quantity());
            else {
                reserved = Math.subtractExact(reserved, item.quantity());
                if (target.equals("CONFIRMED")) onHand = Math.subtractExact(onHand, item.quantity());
            }
            repository.stock(stock, onHand, reserved);
        }
        return repository.transition(reservation, target, now);
    }
    private Map<String, Stock> requireStocks(List<Item> items, boolean lock) {
        Map<String, Stock> result = repository.stocks(items, lock).stream().collect(Collectors.toMap(Stock::productId, s -> s));
        if (result.size() != items.size()) throw new ApiException(404, "INVENTORY_NOT_FOUND", "Không tìm thấy inventory cho một hoặc nhiều sản phẩm.");
        return result;
    }
    public static List<Item> canonical(List<Item> items) {
        Set<String> ids = new HashSet<>();
        for (Item item : items) {
            UuidValue.parse(item.productId());
            if (!ids.add(item.productId())) throw new ApiException(400, "VALIDATION_ERROR", "Không được lặp productId.");
        }
        return items.stream().sorted(Comparator.comparing(Item::productId)).toList();
    }
    private String hash(Object value) { return HexFormat.of().formatHex(TokenRegistry.sha256(mapper.writeValueAsString(value))); }
    private ReservationView view(Reservation r) {
        return new ReservationView(r.id(), r.orderId(), r.status(), repository.items(r.id()),
                r.expiresAt() == null ? null : UtcTimestamp.format(r.expiresAt()), r.failureCode(),
                UtcTimestamp.format(r.createdAt()), UtcTimestamp.format(r.updatedAt()), r.version());
    }
    private Outcome success(int status, Reservation r, String location) {
        return new Outcome(status, mapper.writeValueAsString(ApiResponse.of(view(r))), location, false);
    }
    private Outcome insufficient(Context context, Reservation reservation) {
        var detail = new ErrorResponse.Detail("items", "INSUFFICIENT_STOCK", "Không đủ tồn kho; reservationId=" + reservation.id());
        var body = new ErrorResponse(new ErrorResponse.ErrorBody("INSUFFICIENT_STOCK", "Không đủ tồn kho.", List.of(detail),
                UtcTimestamp.format(clock.instant()), context.correlationId()));
        return new Outcome(409, mapper.writeValueAsString(body), null, false);
    }
    private Outcome mismatch(Context context) { return failure(context, 422, "RESERVATION_MISMATCH", "orderId không khớp reservation."); }
    private Outcome stateConflict(Context context) { return failure(context, 409, "RESERVATION_STATE_CONFLICT", "Trạng thái reservation không cho phép action."); }
    private Outcome failure(Context context, int status, String code, String message) {
        var body = new ErrorResponse(new ErrorResponse.ErrorBody(code, message, List.of(), UtcTimestamp.format(clock.instant()), context.correlationId()));
        return new Outcome(status, mapper.writeValueAsString(body), null, false);
    }
    private static ApiException notFound() { return new ApiException(404, "RESERVATION_NOT_FOUND", "Không tìm thấy reservation."); }
}
