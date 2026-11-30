# Inventory Service

Java 21, Spring Boot 4.1.3, Maven 3.9.16/Wrapper 3.3.4; port 8083, package `com.distributedshop.inventory`. Tái sử dụng nền tảng, JSON/error/correlation filters, Docker và thư viện kiểm thử của Product; không sửa logic Product. [Inventory Contract](../docs/api-contracts/inventory-service.md) là nguồn đặc tả.

## Chạy và kiểm thử

Từ gốc workspace, JDK 21 và Docker Linux containers đang chạy:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\inventory-service\Initialize-DemoConfig.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\inventory-service\Test-Inventory.ps1
docker compose -p distributed-shop build inventory-service
docker compose -p distributed-shop up -d --wait --wait-timeout 180 inventory-service
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\inventory-service\Smoke-Inventory.ps1
```

Helper chỉ bổ sung cặp ORDER_TO_INVENTORY_TOKEN / ORDER_TO_INVENTORY_TOKEN_SHA256 còn thiếu vào .env, không thay cấu hình cũ hoặc in giá trị. Container chỉ nhận digest và INVENTORY_DB_PASSWORD, không nhận token plaintext/root password. Thiếu/sai digest làm startup thất bại. Chỉ service:order được gọi API; token CUSTOMER không được Inventory nhận diện nên trả 401 theo common conventions. Auth demo chỉ dành localhost/mạng cô lập, chưa phù hợp Internet.

Các biến: INVENTORY_DB_HOST/PORT (host mặc định 127.0.0.1/3306; trong Compose mysql/3306), INVENTORY_DB_PASSWORD, ORDER_TO_INVENTORY_TOKEN_SHA256, INVENTORY_PORT (8083), INVENTORY_CPUS (1), INVENTORY_MEMORY_LIMIT (512m), RESERVATION_TTL_SECONDS (300), RECONCILIATION_INTERVAL_SECONDS (5). TTL/interval phải dương. TTL tính bằng đồng hồ database, không thay deadline đã lưu khi đổi cấu hình.

## API nội bộ

Tất cả route bắt đầu `/internal/v1/inventory`, yêu cầu bearer service:order; không công khai qua Gateway. Body JSON, UUID v4 lowercase, timestamp UTC millisecond; lỗi và X-Correlation-ID dùng conventions chung.

| Method / path | Kết quả |
| --- | --- |
| POST /availability | 200, availability primary; không cần key |
| POST /reservations | 201 + Location; thiếu hàng 409 và REJECTED bền vững |
| GET /reservations/{reservationId} | 200 trạng thái authoritative; 404 nếu không tồn tại |
| GET /reservations/by-order/{orderId} | 200 trạng thái authoritative; 404 nếu không tồn tại |
| POST /reservations/{reservationId}/confirm | 200 CONFIRMED hoặc 409 khi hết hạn/xung đột |
| POST /reservations/by-order/{orderId}/release | 200; tạo tombstone nếu chưa reserve |
| POST /reservations/{reservationId}/returns | 200 RETURNED toàn bộ sau CONFIRMED; chỉ phục hồi có audit phía Order |

Mọi POST mutation yêu cầu Idempotency-Key 16..128 ký tự theo contract. Replay giữ nguyên status/body/Location cũ và thêm Idempotency-Replayed, không thay thế GET trạng thái hiện tại. Khi REQUEST_IN_PROGRESS, chờ Retry-After rồi retry cùng key/body. Không dùng key mới để tránh timeout.

## Dữ liệu và concurrency

Chỉ inventory_db/inventory_user, guard datasource/primary như Product, Hibernate validate. Flyway V1 tạo inventory_stock, inventory_orders (fence theo order), reservations, reservation_items và idempotency_records; V2 seed đúng năm productId với tồn 10/50/20/0/100, reserved=0, version=1. Không truy cập database Product hoặc service khác. Migration chạy một lần, không seed lại khi restart.

JDBC repository thực hiện mutation trong transaction cục bộ; entity tồn kho phục vụ schema validation. Thứ tự khóa: idempotency scope -> order fence -> reservation -> từng stock theo productId ASC. Unique orderId/reservationId, fingerprint items đã sắp xếp, CHECK constraints và cập nhật version bảo vệ batch tất cả hoặc không gì cả. Không dùng khóa trong RAM/Redis để quyết định tồn. Dùng upsert giữ exclusive lock khi claim key, tránh nâng shared lock gây deadlock khi cùng key.

Reserve tăng reserved; confirm giảm onHand và reserved; release/expire giảm reserved; return tăng onHand đúng một lần. Worker quét tối đa 100 reservation/lượt, mặc định mỗi 5 giây; action/query cũng kiểm tra deadline dưới cùng khóa. Confirm chỉ thắng khi now < expiresAt sau khi có khóa stock. Tombstone chặn reserve đến muộn. Idempotency/REJECTED/tombstone giữ suốt vòng đời dữ liệu demo, chưa có purge.

## Kết quả nghiệm thu nhiệm vụ 06

- Maven `verify`: **15/15 pass** (2 unit, 13 MySQL/HTTP integration), không skip. Bao gồm batch rollback, retry/business key, release/confirm/return trùng, auth/validation, hết hạn, worker, tombstone và race condition.
- **100 HTTP reserve độc lập** đồng thời trên stock 10 trong MySQL Testcontainers tmpfs: **10 ACTIVE, 90 INSUFFICIENT_STOCK**, onHand=10, reserved=10, available=0; không âm. Lượt nghiệm thu 779 ms; đây là kiểm thử Inventory riêng, không phải 100 order end-to-end hoặc benchmark scaling.
- HTTP trên container thật: availability/query/confirm/release/returns 200, reserve/replay 201, late reserve sau tombstone 409, thiếu token 401. Smoke dùng SKU và order UUID ngẫu nhiên riêng, dọn đúng fixture sau khi chạy; kiểm tra nguyên năm row seed và version trước/sau không đổi. Testcontainers không mount hoặc xóa volume demo.
- Container running/healthy, readiness Actuator UP, non-root 10001, loopback 8083. Ba mẫu gần nghỉ: CPU 0.13/0.21/0.16%, RAM 250.2 MiB/512 MiB. Log và source đã được kiểm tra không chứa credential cục bộ.
- Đã xử lý tranh chấp claim cùng key và loại bỏ SQL VALUES() deprecated; không thay API Contract. Chưa tích hợp Order/Payment/Gateway hoặc RabbitMQ. Quyết định recovery có audit cho returns sẽ thuộc tiến trình Order; Inventory hiện bảo vệ caller, business key và state transition.

Report test/log nằm trong target bị Git bỏ qua. Không xóa volume để test/reset; không purge riêng reservation/idempotency trong vận hành. Script smoke chỉ xóa fixture nó tự tạo, không reset seed hoặc dữ liệu khác.
