# Payment Service — thanh toán mô phỏng

Java 21, Spring Boot 4.1.3, Maven 3.9.16/Wrapper 3.3.4; port 8084, package `com.distributedshop.payment`. Chỉ `payment_db/payment_user`, Flyway V1, Hibernate validate. Không kết nối ngân hàng/ví/thẻ, không có API công khai hoặc Auth Service riêng.

## Chạy và kiểm thử

Từ gốc workspace, với JDK 21, Docker Linux containers và Product/Inventory healthy:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\payment-service\Initialize-DemoConfig.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\payment-service\Test-Payment.ps1
docker compose -p distributed-shop build payment-service order-service
docker compose -p distributed-shop up -d --wait --wait-timeout 180 payment-service
# Chỉ sau khi test đạt và Payment healthy: đặt ORDER_ACCEPT_NEW_ORDERS=true trong .env.
docker compose -p distributed-shop up -d --wait --wait-timeout 180 order-service
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\payment-service\Verify-Baseline.ps1 -RestartPayment
```

Helper cấu hình chỉ kiểm tra/bổ sung cặp ORDER_TO_PAYMENT_TOKEN / PAYMENT_TO_ORDER_TOKEN và digest còn thiếu, không rotate hoặc in credential. Cấu hình mẫu giữ gate Order đóng cho môi trường mới. Nhiệm vụ 08 mở gate cục bộ sau khi kiểm chứng bốn service thật; không dùng kết quả test double để mở gate.

Test-Payment.ps1 build JAR Order thật rồi chạy Payment/MySQL tmpfs riêng cùng tiến trình Order từ JAR đó, gọi Product/Inventory thật đang chạy. Mỗi service dùng đúng database/user của mình; test harness tạo SKU riêng bằng tài khoản sở hữu tương ứng. Không có business test double; proxy chỉ forward HTTP thật hoặc chèn lỗi/mất response. Bộ regression Order cũ vẫn có double riêng, không phải bằng chứng nghiệm thu bốn service.

Verify-Baseline.ps1 gọi cả bốn container thật bằng SKU UUID tạm riêng: APPROVE, DECLINE, delayed success sau expiry/cancellation và stop/start Payment. Script kiểm tra ledger, callback replay, ID/start/deadline không đổi qua restart; chờ mọi giao dịch/callback kết thúc trước khi dừng riêng bốn service dự án để dọn đúng fixture rồi khởi động lại. MySQL không bị dừng/xóa volume. Nếu chưa xác minh được kết quả, giữ fixture để điều tra; không reset kho hoặc gán trạng thái giả. Năm seed Product/Inventory và version được so sánh nguyên trước/sau.

## API nội bộ

Tất cả endpoint yêu cầu opaque bearer `service:order`, xác minh SHA-256 phía server; token CUSTOMER không được nhận diện nên trả 401. Chỉ cho phép method/path đã khai báo; sai quyền trả 403. Không tin X-Caller/customerId tự khai. Header correlation/error/JSON strict tái sử dụng nền tảng hiện có.

| Endpoint | Kết quả |
| --- | --- |
| POST /internal/v1/payments | 202 PENDING + Location sau xác minh Order; key mới cùng snapshot 200; closure 409 |
| GET /internal/v1/payments/{paymentId} | 200 PaymentView; 404 nếu không tồn tại |
| GET /internal/v1/payments/by-order/{orderId} | 200 PaymentView; 404 nếu không tồn tại |
| POST /internal/v1/payments/closures | 200 CLOSED/final hoặc 202 nếu tác vụ đã bắt đầu/chưa kết luận |
| POST /internal/v1/payments/{paymentId}/refunds | 200 REFUNDED toàn phần; lặp no-op, sai điều kiện 409 |

Mọi POST bắt buộc Idempotency-Key. Replay giữ nguyên status/body/Location cũ; caller phải GET trạng thái hiện tại. `expectedAmount` chỉ để đối chiếu; amount/currency/reservation/scenario lấy từ payment-context của Order. Chỉ integer VND 0..9000000000000; unknown field/giá hoặc scenario do caller Payment gửi bị từ chối. Chi tiết tại [Payment Contract](../docs/api-contracts/payment-service.md).

## Tính đúng đắn và phục hồi

V1 tạo payment_orders (fence), payments (unique orderId), payment_work, payment_ledger, api_idempotency, payment_notifications. Giữ record/tombstone/idempotency trong vòng đời demo, chưa purge. Không truy cập database Order hoặc Inventory từ ứng dụng Payment.

Tạo giao dịch claim key bằng transaction ngắn, thả khóa trước HTTP payment-context rồi khóa lại business key để kiểm tra closure trước commit PENDING/work/response. Closure trong lúc đang gọi Order vẫn thắng khi đã tạo tombstone. 5xx trước khi nhận việc không bị lưu thành kết quả bất biến.

Worker kiểm tra closure và đánh dấu bắt đầu dưới cùng khóa order/payment; đóng trước start tạo CLOSED và không debit. APPROVE/DECLINE kết thúc bằng transaction cục bộ; DELAYED_APPROVE/DELAYED_DECLINE lưu UNKNOWN với startedAt/resolveAt cố định, mặc định trễ 30 giây. Resolver sau restart dùng deadline/scenario đã lưu, kể cả closure đến sau start. Timeout không đổi giao dịch thành FAILED.

Ledger unique (paymentId, DEBIT/REFUND) và khóa trạng thái bảo đảm tối đa một debit và một full refund. Refund cần đúng order, SUCCEEDED và closureRequested. SUCCEEDED/FAILED/REFUNDED cùng event notification được commit nguyên tử. Callback dùng eventId/key/payload/correlation cố định, claim lease rồi thả transaction trước HTTP, retry 1/2/4 giây, sau đó mỗi 5 giây; quá 900 giây hoặc lỗi vĩnh viễn giữ record để manual review. Callback mất không đổi kết quả tài chính; Order polling vẫn phục hồi được.

Order đã được bổ sung pha RECONCILE: sau retry nhanh, GET có thẩm quyền rồi phát lại ý định chưa hoàn tất bằng đúng request/key cũ mỗi interval. Deadline/unresolvedSince không reset, không phát mutation khi MANUAL_REVIEW. Kiểm thử restart đã bắt được trường hợp closure chưa đến Payment sau outage; bản sửa giữ COMPENSATING tới khi closure/refund/release được xác minh, không cần sửa trạng thái thủ công.

## Cấu hình và giới hạn

PAYMENT_DB_HOST/PORT/PASSWORD; ORDER_SERVICE_URL; ORDER_TO_PAYMENT_TOKEN_SHA256; PAYMENT_TO_ORDER_TOKEN. Compose chỉ nhận credential cần thiết, không có root password/customer token. Debug bind 127.0.0.1:8084; runtime non-root 10001, mặc định 1 CPU/512 MiB, Actuator readiness gồm DB và không lộ chi tiết.

PAYMENT_SIMULATION_DELAY_SECONDS=30 chỉ áp dụng hai scenario DELAYED, không nhận delay từ client; đổi cấu hình không viết lại deadline cũ. HTTP connect/request=1/3 giây, deadline gồm đọc body, retry backoff=1,2,4, reconciliation=5 giây, manual threshold=900 giây. PAYMENT_WORKER_INTERVAL_MILLIS=500. Các cấu hình thời gian phải dương, connect không vượt request; HTTP client không tự retry POST.

Auth và thanh toán chỉ dành demo tin cậy; chưa có Gateway/Frontend/broker, công cụ phục hồi MANUAL_REVIEW có audit hoặc HA/scaling. Không tuyên bố exactly-once delivery; chống trùng dựa transaction, constraint và idempotency.

## Nghiệm thu nhiệm vụ 08

Payment Maven verify **16/16 pass** (14 integration, 2 unit), Order regression **24/24 pass**, không skip; Docker build thành công. 24 charge đồng thời cho cùng order chỉ tạo một payment/debit; 12 refund đồng thời chỉ có một credit. Có kiểm chứng callback mất response/event trùng, context amount/reservation/auth, closure trước late charge, expiry/cancellation, zero VND và khôi phục simulation đã bắt đầu bằng context mới.

Bốn container thật đã đạt APPROVE: Order CONFIRMED/Payment SUCCEEDED 500000 VND, SKU tạm 10→8; DECLINE: CANCELLED/FAILED, tồn 10 và không debit; hai ca delayed success sau expiry/hủy: CANCELLED/REFUNDED, tồn 10, mỗi ca một debit/một refund. Stop/start Payment giữ nguyên paymentId, startedAt và resolveAt. Đã sửa khoảng trống đối soát chỉ đọc sau hết retry của Order; regression chứng minh phát lại cùng closure key sau outage rồi bù hoàn tất. Không thay API Contract hoặc gán trạng thái/ledger thủ công để làm test đạt.

Sau dọn fixture: đúng năm seed giá/tồn/version ban đầu, reserved=0, không còn order/payment/reservation/callback thử nghiệm. MySQL container/volume được giữ nguyên; cả bốn service healthy, gate Order cục bộ mở sau kiểm chứng. Ba mẫu gần nghỉ ngày 2026-11-30 khoảng 15:17 UTC+07: Payment CPU 0.34–0.44%, RAM 244.9 MiB/512 MiB; Order CPU 0.43–0.95%, RAM 255.0–255.3 MiB/512 MiB. Đây chưa phải benchmark tải. Log/source được rà soát không chứa credential cục bộ; không commit/push.
