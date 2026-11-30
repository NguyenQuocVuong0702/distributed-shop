# Order Service — baseline REST

Java 21, Spring Boot 4.1.3, Maven 3.9.16/Wrapper 3.3.4; port 8081, package `com.distributedshop.order`. Tái sử dụng nền tảng Product/Inventory; chỉ dùng `order_db/order_user`, Flyway V1 và Hibernate validate. Payment chạy service riêng; Order image không chứa test double hoặc RabbitMQ.

## Chạy và kiểm thử

Yêu cầu JDK 21, Docker Linux containers và MySQL/Product/Inventory hiện có đang healthy. Từ gốc workspace:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\order-service\Initialize-DemoConfig.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\order-service\Test-Order.ps1
docker compose -p distributed-shop build order-service
docker compose -p distributed-shop up -d --wait --wait-timeout 180 order-service
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\order-service\Smoke-Order.ps1 -Restart
```

**Gate mặc định `ORDER_ACCEPT_NEW_ORDERS=false`:** khi đóng, POST tạo đơn mới trả 503 SERVICE_UNAVAILABLE trước quote/reserve, không lưu đơn hay kết quả 503 vĩnh viễn. Các đơn/ý định đã có vẫn được worker phục hồi và replay đã hoàn tất vẫn hoạt động. Nhiệm vụ 08 đã triển khai Payment, kiểm thử bốn service thật và mở gate trong .env cục bộ sau khi test đạt/Payment healthy. Cấu hình mẫu vẫn đóng gate cho môi trường mới; chỉ bật sau kiểm chứng, không có chế độ giả APPROVE trong runtime.

Test-Order.ps1 chạy Maven `verify` với MySQL Order tmpfs riêng, credential ngẫu nhiên. Bộ test gọi **Product/Inventory thật đang chạy** qua proxy chỉ dùng để chèn lỗi/mất response, với hai SKU UUID ngẫu nhiên riêng; test harness dùng đúng product_user/inventory_user để tạo/dọn fixture. Order application không nhận quyền truy cập database của peer. Payment test double nằm hoàn toàn trong `src/test`, kiểm tra payment-context qua HTTP và chỉ dùng cho kiểm thử.

Test dừng/đợi request đang bay, release hoặc return fixture qua Inventory API, rồi dọn đúng order/SKU/idempotency tạm. So sánh nguyên năm seed Product/Inventory và version trước/sau; không reset seed, không xóa volume demo. Nếu cleanup không xác minh được trạng thái, báo lỗi và giữ fixture để điều tra. Report/log ở `target/`, được Git bỏ qua.

## API

| Endpoint | Quyền và kết quả |
| --- | --- |
| POST /api/v1/orders | CUSTOMER, key bắt buộc; 202 PENDING sau quote và commit; 503 nếu gate đóng |
| GET /api/v1/orders/{orderId} | CUSTOMER chủ đơn; 404 nếu thiếu hoặc thuộc người khác |
| GET /api/v1/orders?page=0&size=20&status=CONFIRMED | Chỉ đơn của principal; status tùy chọn, createdAt DESC/orderId DESC |
| POST /api/v1/orders/{orderId}/cancellations | Chủ đơn, key bắt buộc; 202 COMPENSATING hoặc no-op 200; 409 khi không được hủy |
| GET /internal/v1/orders/{orderId}/payment-context | Chỉ service:payment; snapshot server và paymentAllowed |
| POST /internal/v1/orders/{orderId}/payment-results | Chỉ service:payment, key; inbox bền vững trước 202; callback chỉ đánh thức đối soát |

Request/response/lỗi theo [Order Contract](../docs/api-contracts/order-service.md) và [common conventions](../docs/api-contracts/common-conventions.md). Không nhận giá/customerId do client đặt; simulationScenario bỏ qua thì APPROVE, explicit null bị từ chối. Quote được xác minh items/quantity/lineAmount/total/currency/version, tính lại bằng long và kiểm tra giới hạn VND. Snapshot đã lưu không đổi theo giá catalog mới.

## Dữ liệu và phục hồi

Flyway V1 tạo orders (đủ 10 trạng thái), order_items, order_progress, order_actions, api_idempotency và payment_inbox. Không có khóa ngoại xuyên database, không seed đơn hàng. Timestamp UTC millisecond, CHECK tiền và quantity, index theo customer/status/thời gian, version/CAS khi đổi Order.

API tạo đơn claim key bằng lease database ngắn, thả transaction trước HTTP quote, rồi kiểm tra owner và commit Order/snapshot/idempotency/job nguyên tử. Claim hết hạn có thể phục hồi; cùng key/payload đã hoàn tất replay response cũ. Không quote lại đơn đã lưu. Lỗi Product tạm thời không bị lưu thành response bất biến; request đang xử lý trả 409/Retry-After: 1.

Worker claim lease lưu bền, lưu ý định/request/key theo action trước HTTP, xác minh owner/state khi nhận kết quả; không giữ transaction database qua HTTP. JSON action có thứ tự map key cố định và luôn dùng lại request/key đã lưu qua restart. Worker là tầng sở hữu retry; tắt retry kết nối và non-idempotent tự động của JDK theo [Java 21 HttpClient properties](https://docs.oracle.com/en/java/javase/21/docs/api/java.net.http/module-summary.html). Deadline 3 giây bao gồm connect và đọc toàn bộ body; connect tối đa 1 giây.

Retry mặc định 1/2/4 giây, sau đó lưu pha RECONCILE và đối soát mỗi 5 giây. Khi GET hiện tại cho thấy ý định chưa hoàn tất, phát lại đúng request/key đã lưu (reserve/charge/confirm hoặc closure/release/refund); không tạo action/key mới để tránh timeout. Đây là phục hồi ý định cũ sau lỗi, không thêm vòng retry ẩn trong HTTP client. Nghĩa vụ chưa rõ quá 900 giây chuyển MANUAL_REVIEW, giữ resumeState/ID/key/deadline và ngừng tự phát mutation. Không reset unresolvedSince khi đổi bước, retry hoặc restart. Callback có inbox unique eventId và payload hash, không trực tiếp gán kết quả thanh toán hoặc đảo trạng thái cuối.

RESERVING đối soát Inventory theo order trước/sau POST, không dựa vào response replay cũ. Lưu CONFIRMING bằng CAS trước lệnh confirm; từ lúc đó khách không được hủy. Confirm timeout giữ CONFIRMING rồi GET Inventory, không refund song song với xuất kho chưa rõ kết quả.

Hủy lưu COMPENSATING và vô hiệu lease cũ. Worker dùng Payment closure và Inventory release/tombstone; vẫn release kho nếu Payment lỗi, nhưng chỉ CANCELLED khi closure được xác minh, tiền FAILED/CLOSED/REFUNDED và tồn RELEASED/EXPIRED/RETURNED/REJECTED. UNKNOWN/PENDING không bị coi là thất bại. SUCCEEDED đến muộn sau expiry/hủy phải đối soát và refund trước CANCELLED. Phát hiện kho đã CONFIRMED trong bước bù chuyển MANUAL_REVIEW; không tự return nếu chưa có quyết định phục hồi có audit.

## Cấu hình và giới hạn

.env helper chỉ bổ sung cặp ORDER_TO_PAYMENT_TOKEN / PAYMENT_TO_ORDER_TOKEN và digest còn thiếu, không thay credential cũ. Container dùng password order_user, digest hai CUSTOMER/PAYMENT_TO_ORDER, cùng token outbound riêng cho Product/Inventory/Payment; không dùng root. Không log token/digest/password; opaque bearer mapping và JSON/error/correlation filters dùng nền tảng Product. API internal không public qua Gateway, debug chỉ loopback; auth hiện chỉ dành demo tin cậy.

Các biến chính: ORDER_DB_HOST/PORT/PASSWORD; PRODUCT_SERVICE_URL, INVENTORY_SERVICE_URL, PAYMENT_SERVICE_URL; token/digest như common conventions; ORDER_ACCEPT_NEW_ORDERS; HTTP_CONNECT_TIMEOUT_SECONDS=1, HTTP_REQUEST_TIMEOUT_SECONDS=3, RETRY_BACKOFF_SECONDS=1,2,4, RECONCILIATION_INTERVAL_SECONDS=5, MANUAL_REVIEW_THRESHOLD_SECONDS=900. Worker interval ORDER_WORKER_INTERVAL_MILLIS=500; CPU/RAM Compose ORDER_CPUS=1, ORDER_MEMORY_LIMIT=512m, ORDER_PORT=8081. Actuator chỉ expose health/readiness/liveness tối thiểu.

Nhiệm vụ 08 đã nghiệm thu baseline với Payment thật: APPROVE/DECLINE, late payment/expiry/cancellation, callback retry, ledger chống trùng và restart. Chạy [Test-Payment.ps1](../payment-service/Test-Payment.ps1) và [Verify-Baseline.ps1](../payment-service/Verify-Baseline.ps1) để có bằng chứng bốn service thật; Test-Order.ps1 vẫn là regression cục bộ có Payment double. Chưa có Gateway/broker; công cụ resume MANUAL_REVIEW/return có audit, scaling và messaging ở bước sau. Smoke-Order.ps1 không tạo đơn trên seed khi gate mở.

## Nghiệm thu nhiệm vụ 07

Maven `verify` và Docker build thành công; **24/24 test pass** (3 unit, 21 integration), không skip. Đã gọi Product/Inventory thật cho SKU tạm: quote 2 × 1000 = 2000 VND, reserve đúng 2, confirm hoặc release/return đúng lượng. Có kiểm tra thiếu hàng, idempotency đồng thời, ownership, snapshot, Product timeout cả header/body, Inventory 503, mất response sau reserve/confirm, hủy cạnh tranh kết quả đến muộn, callback inbox, expiry/refund và MANUAL_REVIEW. Context Order mới khôi phục intent/key/lease hết hạn từ database và tiếp tục cùng order, không giữ hàng lần hai.

Runtime HTTP: list 200, ID không tồn tại 404, thiếu token 401, CUSTOMER gọi internal 403, unknown field 400, tạo đơn hợp lệ 503 do gate đóng. Restart container Order giữ nguyên schema/danh sách và không thay container peer hoặc volume MySQL. Audit sau test: Product còn 5 sản phẩm đúng giá/version; Inventory còn 5 stock với tồn 10/50/20/0/100, reserved=0, version=1, không còn reservation tạm. Order demo không có đơn/job được nhận khi gate đóng.

Container running/healthy, non-root 10001, giới hạn 1 CPU/512 MiB; ba mẫu gần nghỉ ngày 2026-11-30 khoảng 14:30 UTC+07: CPU 0.78/1.56/0.73%, RAM 246.2–246.4 MiB. Đây là số đo tức thời, chưa phải benchmark tải. Đã sửa binding scenario tùy chọn/default và Retry-After cho key đang xử lý; rà soát log/source không phát hiện credential cục bộ. Không sửa Product/Inventory hoặc contract, không xóa volume, commit hay push.
