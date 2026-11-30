package com.distributedshop.order.service;

import com.distributedshop.order.config.*;
import com.distributedshop.order.dto.*;
import com.distributedshop.order.dto.OrderRequests.Item;
import com.distributedshop.order.repository.OrderRepository;
import com.distributedshop.order.repository.OrderRepository.*;
import com.distributedshop.order.service.PeerClient.*;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import org.slf4j.*;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class OrderWorker {
    private static final Logger log = LoggerFactory.getLogger(OrderWorker.class);
    private record Job(Header order, Progress progress, String owner) { }
    private static class StaleWork extends RuntimeException { }
    private final OrderRepository repository;
    private final LocalTransactions transactions;
    private final PeerClient peers;
    private final OrderSettings settings;
    private final JsonMapper mapper;
    public OrderWorker(OrderRepository repository, LocalTransactions transactions, PeerClient peers, OrderSettings settings, JsonMapper mapper) {
        this.repository = repository; this.transactions = transactions; this.peers = peers; this.settings = settings; this.mapper = mapper;
    }
    public void runOnce() {
        for (String id : repository.due()) {
            Job job = claim(id);
            if (job == null) continue;
            MDC.put("correlationId", job.order().correlation());
            try {
                switch (job.order().state()) {
                    case RESERVING -> reserve(job);
                    case PAYMENT_PENDING, PAYMENT_UNKNOWN -> payment(job);
                    case CONFIRMING -> confirm(job);
                    case COMPENSATING -> compensate(job);
                    default -> throw new IllegalStateException("Không có action cho trạng thái Order.");
                }
            } catch (StaleWork ignored) {
                // A cancellation, expired lease or manual review took ownership; its durable work continues.
            } catch (Failure failure) {
                failed(job, failure);
            } catch (RuntimeException failure) {
                log.warn("Order action chưa hoàn tất; lưu tiến độ để phục hồi, loại lỗi={}", failure.getClass().getSimpleName());
                failed(job, new Failure("LOCAL_PROCESSING_ERROR", true, 0));
            } finally { MDC.remove("correlationId"); }
        }
    }
    private Job claim(String id) {
        return transactions.run(() -> {
            Header order = repository.find(id, true).orElse(null);
            if (order == null || order.state().terminal() || order.state() == OrderState.MANUAL_REVIEW) return null;
            Progress progress = repository.progress(id, true);
            Instant now = repository.now();
            if (progress.nextAt().isAfter(now) || (progress.leaseUntil() != null && progress.leaseUntil().isAfter(now))) return null;
            if (dueManual(progress, now)) { repository.manual(order); return null; }
            if (order.state() == OrderState.PENDING) order = repository.change(order, OrderState.RESERVING, null, null, false, null);
            String owner = UUID.randomUUID().toString();
            repository.lease(id, owner, now.plusSeconds(Math.addExact(Math.multiplyExact(settings.requestTimeout.toSeconds(), 8), 20)));
            return new Job(order, progress, owner);
        });
    }
    private void reserve(Job job) {
        Header order = job.order();
        Reservation reservation = peers.reservation(order.id(), order.correlation());
        if (reservation == null) {
            var body = Map.of("orderId", order.id(), "items", items(order));
            Reply result = action(job, false, "RESERVE", "/internal/v1/inventory/reservations", body);
            if (result.status() >= 400 && !Set.of("INSUFFICIENT_STOCK", "RESERVATION_CLOSED").contains(PeerClient.code(result))) PeerClient.requireSuccess(result);
            reservation = peers.reservation(order.id(), order.correlation());
        }
        verifyReservation(order, reservation, false);
        switch (reservation.status()) {
            case "ACTIVE" -> finish(job, OrderState.PAYMENT_PENDING, reservation.reservationId(), null, null, 0);
            case "REJECTED" -> finish(job, OrderState.REJECTED, reservation.reservationId(), null, "INSUFFICIENT_STOCK", 0);
            case "RELEASED", "EXPIRED", "RETURNED" -> finish(job, OrderState.COMPENSATING, reservation.reservationId(), null, "RESERVATION_EXPIRED", 0);
            default -> throw PeerClient.invalid();
        }
    }
    private void payment(Job job) {
        Header order = job.order();
        Reservation reservation = peers.reservation(order.id(), order.correlation());
        verifyReservation(order, reservation, false);
        if (!reservation.status().equals("ACTIVE")) {
            if (reservation.status().equals("CONFIRMED")) throw PeerClient.invalid();
            finish(job, OrderState.COMPENSATING, reservation.reservationId(), null, "RESERVATION_EXPIRED", 0);
            return;
        }
        Payment payment = peers.payment(order.id(), order.correlation());
        if (payment == null) {
            Reply result = action(job, true, "CHARGE", "/internal/v1/payments", Map.of("orderId", order.id(),
                    "reservationId", order.reservationId(), "expectedAmount", order.total(), "currency", "VND"));
            if (result.status() >= 400 && !Set.of("PAYMENT_CLOSED", "ORDER_NOT_PAYABLE").contains(PeerClient.code(result))) PeerClient.requireSuccess(result);
            payment = peers.payment(order.id(), order.correlation());
        }
        verifyPayment(order, payment, false);
        switch (payment.status()) {
            case "SUCCEEDED" -> finish(job, OrderState.CONFIRMING, null, payment.paymentId(), null, 0);
            case "FAILED" -> finish(job, OrderState.COMPENSATING, null, payment.paymentId(), "SIMULATED_DECLINE", 0);
            case "CLOSED", "REFUNDED" -> finish(job, OrderState.COMPENSATING, null, payment.paymentId(), "PAYMENT_CLOSED", 0);
            case "PENDING" -> finish(job, OrderState.PAYMENT_PENDING, null, payment.paymentId(), null, settings.reconciliationSeconds);
            case "UNKNOWN" -> finish(job, OrderState.PAYMENT_UNKNOWN, null, payment.paymentId(), null, settings.reconciliationSeconds);
            default -> throw PeerClient.invalid();
        }
    }
    private void confirm(Job job) {
        Header order = job.order();
        Payment payment = peers.payment(order.id(), order.correlation());
        verifyPayment(order, payment, false);
        if (!payment.status().equals("SUCCEEDED")) throw PeerClient.invalid();
        Reservation reservation = peers.reservation(order.id(), order.correlation());
        verifyReservation(order, reservation, false);
        if (reservation.status().equals("ACTIVE")) {
            Reply reply = action(job, false, "CONFIRM", "/internal/v1/inventory/reservations/" + order.reservationId() + "/confirm", Map.of("orderId", order.id()));
            if (reply.status() >= 400 && !Set.of("RESERVATION_EXPIRED", "RESERVATION_STATE_CONFLICT").contains(PeerClient.code(reply))) PeerClient.requireSuccess(reply);
            reservation = peers.reservation(order.id(), order.correlation());
            verifyReservation(order, reservation, false);
        }
        switch (reservation.status()) {
            case "CONFIRMED" -> finish(job, OrderState.CONFIRMED, null, null, null, 0);
            case "EXPIRED", "RELEASED" -> finish(job, OrderState.COMPENSATING, null, null, "INVENTORY_CONFIRM_REJECTED", 0);
            default -> throw PeerClient.invalid();
        }
    }
    private void compensate(Job job) {
        Header order = job.order();
        Payment payment = null;
        Reservation reservation = null;
        Failure problem = null;
        try {
            Payment observed = mutationBudget(job) ? null : peers.payment(order.id(), order.correlation());
            if (observed == null || !observed.closureRequested()) {
                PeerClient.requireSuccess(action(job, true, "CLOSE", "/internal/v1/payments/closures",
                        Map.of("orderId", order.id(), "reason", "ORDER_COMPENSATION")));
            }
            payment = peers.payment(order.id(), order.correlation());
            if (payment == null) throw new Failure("PAYMENT_CLOSURE_UNVERIFIED", true, 0);
            verifyPayment(order, payment, true);
            if (!payment.closureRequested()) throw new Failure("PAYMENT_CLOSURE_UNVERIFIED", true, 0);
        } catch (Failure failure) { problem = failure; }
        // An unavailable Payment must not prevent releasing stock; it does prevent CANCELLED.
        try {
            Reservation observed = mutationBudget(job) ? null : peers.reservation(order.id(), order.correlation());
            if (observed == null || observed.status().equals("ACTIVE")) {
                Reply released = action(job, false, "RELEASE", "/internal/v1/inventory/reservations/by-order/" + order.id() + "/release",
                        Map.of("reason", "ORDER_COMPENSATION"));
                if (released.status() >= 400 && !PeerClient.code(released).equals("RESERVATION_STATE_CONFLICT")) PeerClient.requireSuccess(released);
            }
            reservation = peers.reservation(order.id(), order.correlation());
            if (reservation == null) throw new Failure("INVENTORY_RELEASE_UNVERIFIED", true, 0);
            verifyReservation(order, reservation, true);
            if (reservation.status().equals("CONFIRMED")) throw new Failure("AUDITED_RETURN_REQUIRED", false, 0);
            if (reservation.status().equals("ACTIVE")) throw new Failure("INVENTORY_RELEASE_UNVERIFIED", true, 0);
        } catch (Failure failure) { if (problem == null || !failure.retryable) problem = failure; }
        if (problem != null) throw problem;
        if (payment.status().equals("SUCCEEDED")) {
            PeerClient.requireSuccess(action(job, true, "REFUND", "/internal/v1/payments/" + payment.paymentId() + "/refunds",
                    Map.of("orderId", order.id(), "reason", "ORDER_COMPENSATION")));
            payment = peers.payment(order.id(), order.correlation());
            verifyPayment(order, payment, true);
        }
        if (payment.closureRequested() && Set.of("FAILED", "CLOSED", "REFUNDED").contains(payment.status())
                && Set.of("RELEASED", "EXPIRED", "RETURNED", "REJECTED").contains(reservation.status())) {
            finish(job, OrderState.CANCELLED, reservation.reservationId(), payment.paymentId(), null, 0);
        } else finish(job, OrderState.COMPENSATING, reservation.reservationId(), payment.paymentId(), null, settings.reconciliationSeconds);
    }
    private Reply action(Job job, boolean payment, String type, String route, Object body) {
        Action action = transactions.run(() -> {
            Header current = current(job);
            Progress progress = repository.progress(current.id(), true);
            if (dueManual(progress, repository.now())) { repository.manual(current); return null; }
            Action saved = repository.ensureAction(current.id(), type, route, mapper.writeValueAsString(body));
            repository.sent(current.id(), type);
            return saved;
        });
        if (action == null) throw new StaleWork();
        Reply reply = payment ? peers.payment("POST", action.route(), action.body(), action.key(), job.order().correlation())
                : peers.inventory("POST", action.route(), action.body(), action.key(), job.order().correlation());
        transactions.run(() -> {
            current(job);
            repository.actionResult(job.order().id(), type, reply.status(), mapper.writeValueAsString(reply.json()));
            return null;
        });
        return reply;
    }
    private void finish(Job job, OrderState target, String reservation, String payment, String failure, long delay) {
        transactions.run(() -> {
            Header current = current(job);
            Progress progress = repository.progress(current.id(), true);
            if (dueManual(progress, repository.now())) { repository.manual(current); return null; }
            Header changed = repository.change(current, target, reservation, payment, false, failure);
            repository.schedule(current.id(), phase(target), 0, repository.now().plusSeconds(delay), null, changed.state().terminal());
            return null;
        });
    }
    private void failed(Job job, Failure failure) {
        try {
            transactions.run(() -> {
                Header current = current(job);
                Progress progress = repository.progress(current.id(), true);
                if (!failure.retryable || dueManual(progress, repository.now())) {
                    repository.error(current.id(), failure.code);
                    repository.manual(current); return null;
                }
                if (current.state() == OrderState.PAYMENT_PENDING) current = repository.change(current, OrderState.PAYMENT_UNKNOWN, null, null, false, null);
                int attempts = Math.addExact(progress.attempts(), 1);
                long delay = attempts <= settings.retryBackoff.size() ? settings.retryBackoff.get(attempts - 1) : settings.reconciliationSeconds;
                String nextPhase = attempts > settings.retryBackoff.size() ? "RECONCILE_" + phase(current.state()) : phase(current.state());
                repository.schedule(current.id(), nextPhase, attempts, repository.now().plusSeconds(Math.max(delay, failure.retryAfter)), failure.code, false);
                return null;
            });
        } catch (StaleWork ignored) { }
        catch (RuntimeException ignored) { log.warn("Chưa ghi được retry; lease lưu bền sẽ hết hạn để worker phục hồi."); }
    }
    private Header current(Job job) {
        Header current = repository.find(job.order().id(), true).orElseThrow(StaleWork::new);
        Progress progress = repository.progress(current.id(), true);
        if (!job.owner().equals(progress.owner()) || current.state().terminal() || current.state() == OrderState.MANUAL_REVIEW
                || current.state() != job.order().state()) throw new StaleWork();
        return current;
    }
    private List<Item> items(Header order) { return repository.view(order).items().stream().map(line -> new Item(line.productId(), line.quantity())).toList(); }
    private void verifyReservation(Header order, Reservation reservation, boolean tombstoneAllowed) {
        if (reservation == null || !validId(reservation.reservationId()) || !order.id().equals(reservation.orderId())
                || reservation.status() == null || !Set.of("ACTIVE", "CONFIRMED", "RELEASED", "EXPIRED", "RETURNED", "REJECTED").contains(reservation.status())
                || (order.reservationId() != null && !order.reservationId().equals(reservation.reservationId())) || reservation.items() == null || reservation.version() < 1) throw PeerClient.invalid();
        if (tombstoneAllowed && reservation.status().equals("RELEASED") && reservation.items().isEmpty() && reservation.expiresAt() == null) return;
        try {
            Map<String,Integer> expected = items(order).stream().collect(Collectors.toMap(Item::productId, Item::quantity));
            Map<String,Integer> actual = reservation.items().stream().collect(Collectors.toMap(Item::productId, Item::quantity));
            if (!expected.equals(actual)) throw PeerClient.invalid();
            if (reservation.status().equals("REJECTED")) {
                if (!"INSUFFICIENT_STOCK".equals(reservation.failureCode()) || reservation.expiresAt() != null) throw PeerClient.invalid();
            } else if (reservation.expiresAt() == null || reservation.failureCode() != null) throw PeerClient.invalid();
        } catch (RuntimeException e) { throw PeerClient.invalid(); }
    }
    private void verifyPayment(Header order, Payment payment, boolean closureAllowed) {
        if (payment == null || !validId(payment.paymentId()) || !order.id().equals(payment.orderId()) || !"VND".equals(payment.currency())
                || payment.status() == null || !Set.of("PENDING", "UNKNOWN", "SUCCEEDED", "FAILED", "CLOSED", "REFUNDED").contains(payment.status())
                || (order.paymentId() != null && !order.paymentId().equals(payment.paymentId())) || payment.version() < 1) throw PeerClient.invalid();
        if (payment.status().equals("CLOSED") && payment.closureRequested() && payment.amount() == null && payment.reservationId() == null) return;
        if (!Objects.equals(order.reservationId(), payment.reservationId()) || payment.amount() == null || payment.amount() != order.total()) throw PeerClient.invalid();
        if (payment.status().equals("FAILED") ? !"SIMULATED_DECLINE".equals(payment.failureCode()) : payment.failureCode() != null) throw PeerClient.invalid();
    }
    private static boolean validId(String id) { return id != null && id.matches(UuidValue.PATTERN); }
    private boolean mutationBudget(Job job) { return job.progress().attempts() <= settings.retryBackoff.size(); }
    private static boolean dueManual(Progress progress, Instant now) { return progress.manualAt() != null && !now.isBefore(progress.manualAt()); }
    private static String phase(OrderState state) {
        return switch (state) {
            case PENDING, RESERVING -> "RESERVE";
            case PAYMENT_PENDING, PAYMENT_UNKNOWN -> "PAYMENT";
            case CONFIRMING -> "CONFIRM";
            case COMPENSATING -> "COMPENSATE";
            default -> "NONE";
        };
    }
}
