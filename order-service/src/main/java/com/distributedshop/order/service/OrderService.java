package com.distributedshop.order.service;

import com.distributedshop.order.config.*;
import com.distributedshop.order.dto.*;
import com.distributedshop.order.dto.OrderRequests.*;
import com.distributedshop.order.exception.ApiException;
import com.distributedshop.order.repository.OrderRepository;
import com.distributedshop.order.repository.OrderRepository.*;
import com.distributedshop.order.security.TokenRegistry;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class OrderService {
    public record Context(String principal, String customerId, String correlation) { }
    public record Outcome(int status, String body, String location, boolean replayed) { }
    private record Claim(String owner, Outcome replay) { }
    private final OrderRepository repository;
    private final LocalTransactions transactions;
    private final PeerClient peers;
    private final OrderSettings settings;
    private final JsonMapper mapper;
    private final Clock clock;
    public OrderService(OrderRepository repository, LocalTransactions transactions, PeerClient peers,
                        OrderSettings settings, JsonMapper mapper, Clock clock) {
        this.repository = repository; this.transactions = transactions; this.peers = peers;
        this.settings = settings; this.mapper = mapper; this.clock = clock;
    }
    public Outcome create(Context context, String route, String key, Create input) {
        Create request = canonical(input);
        String hash = hash(request);
        Claim claim = transactions.run(() -> claim(context, route, key, hash, true));
        if (claim.replay() != null) return claim.replay();
        PeerClient.Quote quote;
        try { quote = peers.quote(request, context.correlation()); }
        catch (ApiException e) {
            return transactions.run(() -> {
                requireClaim(context, route, key, hash, claim.owner());
                if (e.status() >= 500) {
                    repository.claim(context.principal(), route, key, null, null);
                    return failure(context, e.status(), e.code(), e.getMessage());
                }
                Outcome result = failure(context, e.status(), e.code(), e.getMessage());
                save(context, route, key, result);
                return result;
            });
        }
        return transactions.run(() -> {
            requireClaim(context, route, key, hash, claim.owner());
            Header order = repository.create(context.customerId(), request.simulationScenario(), context.correlation(),
                    quote.items(), quote.totalAmount(), quote.pricedAt(), settings.manualReviewSeconds);
            Outcome result = success(202, repository.view(order), "/api/v1/orders/" + order.id());
            save(context, route, key, result);
            return result;
        });
    }
    public OrderView get(String id, String customer) {
        return transactions.run(() -> repository.view(owned(id, customer, false)));
    }
    public ApiResponse<List<OrderView>> list(String customer, int page, int size, OrderState status) {
        return transactions.run(() -> repository.list(customer, page, size, status));
    }
    public Outcome cancel(Context context, String route, String key, String id, Cancellation request) {
        return synchronous(context, route, key, request, () -> {
            Header order = owned(id, context.customerId(), true);
            if (order.state() == OrderState.COMPENSATING || order.state() == OrderState.CANCELLED) return success(200, repository.view(order), null);
            if (!order.state().cancellable()) return failure(context, 409, "CANCELLATION_NOT_ALLOWED", "Trạng thái Order không cho phép nhận hủy.");
            order = repository.change(order, OrderState.COMPENSATING, null, null, true, "CUSTOMER_CANCELLED");
            repository.progress(id, true);
            repository.schedule(id, "COMPENSATE", 0, repository.now(), null, false);
            return success(202, repository.view(order), "/api/v1/orders/" + id);
        });
    }
    public Map<String,Object> paymentContext(String id) {
        return transactions.run(() -> {
            Header order = repository.find(id, false).orElseThrow(OrderService::notFound);
            Map<String,Object> result = new LinkedHashMap<>();
            result.put("orderId", id); result.put("reservationId", order.reservationId()); result.put("totalAmount", order.total());
            result.put("currency", "VND"); result.put("simulationScenario", order.scenario().name());
            result.put("paymentAllowed", Set.of(OrderState.PAYMENT_PENDING, OrderState.PAYMENT_UNKNOWN).contains(order.state())
                    && order.reservationId() != null && !order.cancelled());
            result.put("orderVersion", order.version());
            return result;
        });
    }
    public Outcome paymentResult(Context context, String route, String key, String id, PaymentResult event) {
        if (!id.equals(event.data().orderId()) || !event.correlationId().equals(context.correlation())) throw validation();
        try { Instant.parse(event.occurredAt()); } catch (DateTimeException e) { throw validation(); }
        String expected = switch (event.eventType()) { case "PaymentSucceeded" -> "SUCCEEDED"; case "PaymentFailed" -> "FAILED"; default -> "REFUNDED"; };
        if (!expected.equals(event.data().status()) || (expected.equals("FAILED") ? !"SIMULATED_DECLINE".equals(event.data().failureCode()) : event.data().failureCode() != null)) throw validation();
        return synchronous(context, route, key, event, () -> {
            Header order = repository.find(id, true).orElseThrow(OrderService::notFound);
            if (!order.correlation().equals(event.correlationId())) throw validation();
            if (order.paymentId() != null && !order.paymentId().equals(event.data().paymentId())) throw validation();
            if (event.data().amount() != order.total()) throw new ApiException(422, "AMOUNT_MISMATCH", "Số tiền notification không khớp snapshot.");
            if (order.reservationId() != null && !order.reservationId().equals(event.data().reservationId())) throw new ApiException(422, "RESERVATION_MISMATCH", "Reservation notification không khớp.");
            if (!repository.inbox(event.eventId(), id, event.eventType(), hash(event), mapper.writeValueAsString(event))) {
                return failure(context, 409, "EVENT_PAYLOAD_MISMATCH", "eventId đã tồn tại với nội dung khác.");
            }
            if (!order.state().terminal() && order.state() != OrderState.MANUAL_REVIEW) repository.wake(id);
            return success(202, Map.of("eventId", event.eventId(), "accepted", true), null);
        });
    }
    private Outcome synchronous(Context context, String route, String key, Object payload, Supplier<Outcome> work) {
        String hash = hash(payload);
        return transactions.run(() -> {
            Claim claim = claim(context, route, key, hash, false);
            if (claim.replay() != null) return claim.replay();
            Outcome result;
            try { result = work.get(); }
            catch (ApiException e) { result = failure(context, e.status(), e.code(), e.getMessage()); }
            save(context, route, key, result);
            return result;
        });
    }
    private Claim claim(Context context, String route, String key, String hash, boolean create) {
        Idempotency existing = repository.idempotency(context.principal(), route, key, hash);
        if (!existing.hash().equals(hash)) throw new ApiException(409, "IDEMPOTENCY_KEY_REUSED", "Key đã dùng với payload khác.");
        if (existing.status() != null) return new Claim(null, new Outcome(existing.status(), existing.body(), existing.location(), true));
        if (create && !settings.accepting) throw new ApiException(503, "SERVICE_UNAVAILABLE", "Chưa mở nhận đơn mới trước khi Payment sẵn sàng.");
        if (existing.owner() != null && existing.until() != null && existing.until().isAfter(repository.now())) throw inProgress();
        String owner = UUID.randomUUID().toString();
        repository.claim(context.principal(), route, key, owner, repository.now().plus(settings.requestTimeout).plusSeconds(10));
        return new Claim(owner, null);
    }
    private void requireClaim(Context context, String route, String key, String hash, String owner) {
        Idempotency existing = repository.idempotency(context.principal(), route, key, hash);
        if (!Objects.equals(owner, existing.owner()) || existing.status() != null) throw inProgress();
    }
    private void save(Context context, String route, String key, Outcome result) {
        repository.saveResponse(context.principal(), route, key, result.status(), result.body(), result.location());
    }
    private Header owned(String id, String customer, boolean lock) {
        Header order = repository.find(id, lock).orElseThrow(OrderService::notFound);
        if (!order.customerId().equals(customer)) throw notFound();
        return order;
    }
    private Outcome success(int status, Object data, String location) { return new Outcome(status, mapper.writeValueAsString(ApiResponse.of(data)), location, false); }
    private Outcome failure(Context context, int status, String code, String message) {
        var error = new ErrorResponse(new ErrorResponse.ErrorBody(code, message, List.of(), UtcTimestamp.format(clock.instant()), context.correlation()));
        return new Outcome(status, mapper.writeValueAsString(error), null, false);
    }
    public static Create canonical(Create input) {
        Set<String> ids = new HashSet<>();
        for (Item item : input.items()) if (!ids.add(item.productId())) throw validation();
        return new Create(input.items().stream().sorted(Comparator.comparing(Item::productId)).toList(), input.simulationScenario());
    }
    private String hash(Object data) { return HexFormat.of().formatHex(TokenRegistry.sha256(mapper.writeValueAsString(data))); }
    private static ApiException inProgress() { return new ApiException(409, "REQUEST_IN_PROGRESS", "Yêu cầu cùng key đang xử lý; retry sau ít nhất một giây."); }
    private static ApiException notFound() { return new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."); }
    private static ApiException validation() { return new ApiException(400, "VALIDATION_ERROR", "Request không hợp lệ hoặc có productId trùng."); }
}
