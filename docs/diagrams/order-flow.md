# Luồng đặt hàng v1 — Sequence Diagram

Các sơ đồ mô tả **REST ở giai đoạn đầu**, không phải hạ tầng đang chạy. Tham chiếu [quy ước chung](../api-contracts/common-conventions.md), [Order](../api-contracts/order-service.md), [Product](../api-contracts/product-service.md), [Inventory](../api-contracts/inventory-service.md), [Payment](../api-contracts/payment-service.md) và [vòng đời đơn](../architecture/order-lifecycle.md).

`orderId`, `reservationId`, `paymentId` trong đường dẫn là biến thay bằng UUID thực. Mọi POST thay đổi dữ liệu có Idempotency-Key ổn định theo action; mọi bước truyền X-Correlation-ID. Chỉ Client -> Gateway -> Order/Product là công khai; các cuộc gọi `/internal/v1` chỉ diễn ra giữa dịch vụ có quyền. Mỗi transaction chỉ chạm database của chính dịch vụ đó.

Token người dùng được Gateway và đích xác minh; lời gọi nội bộ dùng token riêng của cặp dịch vụ, không dùng header customerId/caller để tự khai danh tính. Các sơ đồ lược bỏ header auth để dễ đọc; vẫn bắt buộc kiểm tra quyền theo common conventions. TTL 300 giây, connect/request timeout 1/3 giây, backoff 1/2/4 giây, interval đối soát 5 giây và ngưỡng 15 phút đều là mặc định cấu hình được.

## 1. Đặt hàng thành công

Ví dụ snapshot: quantity 2, unitPrice 250000 VND, totalAmount 500000 VND. Client không gửi giá hoặc tổng tiền.

```mermaid
sequenceDiagram
    actor C as Client
    participant G as API Gateway
    participant O as Order Service
    participant P as Product Service
    participant I as Inventory Service
    participant Pay as Payment Service
    C->>G: POST /api/v1/orders, items và simulationScenario APPROVE
    G->>O: Chuyển tiếp principal, body và key
    O->>P: POST /internal/v1/products/price-quotes
    P-->>O: 200 snapshot giá, totalAmount 500000, currency VND
    Note over O: Transaction order_db lưu PENDING, snapshot, key và công việc
    O-->>G: 202 OrderView, Location tới GET order
    G-->>C: 202 orderId, status PENDING
    Note over O: Worker lưu RESERVING trước khi gọi Inventory
    O->>I: POST /internal/v1/inventory/reservations
    Note over I: Transaction inventory_db giữ toàn bộ items, ACTIVE, TTL 300 giây
    I-->>O: 201 reservationId, ACTIVE, expiresAt
    Note over O: Lưu reservationId và PAYMENT_PENDING trước khi gửi charge
    O->>Pay: POST /internal/v1/payments, orderId, reservationId, expectedAmount
    Pay->>O: GET /internal/v1/orders/orderId/payment-context
    O-->>Pay: 200 paymentAllowed true, totalAmount 500000, APPROVE
    Note over Pay: Transaction payment_db lưu PENDING, unique orderId và công việc
    Pay-->>O: 202 paymentId, PENDING
    Note over Pay: Worker mô phỏng, commit SUCCEEDED và công việc thông báo
    Pay->>O: POST /internal/v1/orders/orderId/payment-results, PaymentSucceeded
    Note over O: Lưu inbox trước khi phản hồi, chưa gọi Payment trong callback
    O-->>Pay: 202 accepted
    O->>Pay: GET /internal/v1/payments/by-order/orderId
    Pay-->>O: 200 SUCCEEDED, đúng paymentId, amount và currency
    Note over O: CAS sang CONFIRMING thắng trước hủy, lưu ý định confirm
    O->>I: POST /internal/v1/inventory/reservations/reservationId/confirm
    Note over I: Khóa reservation còn hạn, giảm onHand và reserved đúng một lần
    I-->>O: 200 CONFIRMED
    Note over O: Lưu CONFIRMED trong order_db
    C->>G: GET /api/v1/orders/orderId
    G->>O: GET /api/v1/orders/orderId
    O-->>G: 200 OrderView, CONFIRMED
    G-->>C: 200 CONFIRMED, totalAmount 500000 VND
```

Nếu callback chưa tới, Order poll cùng API Payment để tiếp tục. Không cần callback đến đúng một lần. Không gán CONFIRMED chỉ vì HTTP tạo payment trả 202 hoặc GET Payment trả 200.

## 2. Không đủ tồn kho

Tiền điều kiện: Order đã trả 202 và đang RESERVING; quote đã thành công. Inventory còn 1 nhưng yêu cầu 2.

```mermaid
sequenceDiagram
    actor C as Client
    participant G as API Gateway
    participant O as Order Service
    participant I as Inventory Service
    participant Pay as Payment Service
    O->>I: POST /internal/v1/inventory/reservations, quantity 2
    Note over I: Transaction kiểm tra available 1, không giữ dòng nào<br/>Lưu reservation REJECTED và kết quả chống trùng theo orderId
    I-->>O: 409 INSUFFICIENT_STOCK
    O->>I: GET /internal/v1/inventory/reservations/by-order/orderId
    I-->>O: 200 REJECTED, failureCode INSUFFICIENT_STOCK
    Note over O: Lưu REJECTED, failureCode INSUFFICIENT_STOCK
    Note over O,Pay: Chưa từng phát payment, không thu tiền
    C->>G: GET /api/v1/orders/orderId
    G->>O: GET /api/v1/orders/orderId
    O-->>G: 200 OrderView, REJECTED
    G-->>C: 200 REJECTED
```

Replay cùng key vẫn bị từ chối; key mới cùng order cũng không tạo vòng reserve mới. Trường hợp không tìm thấy SKU trả 404, không đồng nhất với thiếu hàng và không tự đi nhánh REJECTED này.

## 3. Thanh toán thất bại nghiệp vụ

Tiền điều kiện: reservation ACTIVE, Order PAYMENT_PENDING; Payment đã nhận request, xác minh context và trả 202. Scenario là DECLINE.

```mermaid
sequenceDiagram
    actor C as Client
    participant G as API Gateway
    participant O as Order Service
    participant I as Inventory Service
    participant Pay as Payment Service
    Note over Pay: Worker mô phỏng DECLINE<br/>Commit FAILED, failureCode SIMULATED_DECLINE, không debit
    Pay->>O: POST /internal/v1/orders/orderId/payment-results, PaymentFailed
    O-->>Pay: 202 sau khi lưu inbox
    O->>Pay: GET /internal/v1/payments/by-order/orderId
    Pay-->>O: 200 FAILED, SIMULATED_DECLINE
    Note over O: Lưu COMPENSATING, failureCode SIMULATED_DECLINE
    O->>Pay: POST /internal/v1/payments/closures, orderId
    Pay-->>O: 200 FAILED, closureRequested true
    O->>I: POST /internal/v1/inventory/reservations/by-order/orderId/release
    Note over I: Nhả reserved đúng một lần, onHand không đổi
    I-->>O: 200 RELEASED
    Note over O: Đã chặn late charge, không còn giữ hàng hoặc tiền đang thu<br/>Lưu CANCELLED
    C->>G: GET /api/v1/orders/orderId
    G->>O: GET /api/v1/orders/orderId
    O-->>G: 200 CANCELLED, failureCode SIMULATED_DECLINE
    G-->>C: 200 CANCELLED
```

Không gọi refund cho FAILED vì chưa debit. Nếu release trả EXPIRED thì cũng đã sạch giữ hàng; nếu CONFIRMED gây 409 phải đối soát/manual review, không gắn CANCELLED ngay. Lỗi kỹ thuật 503 của Payment không được thay bằng nhánh DECLINE này.

## 4. Thanh toán trùng và callback trùng

Tiền điều kiện: Order đã lưu PAYMENT_PENDING và đúng một reservation. Hai lần gửi có thể do retry, worker restart hoặc nhiều replica. Cả hai dùng cùng service principal.

```mermaid
sequenceDiagram
    participant O as Order worker
    participant Pay as Payment Service
    participant I as Inventory Service
    O->>Pay: POST /internal/v1/payments, key payment-charge-demo-0001
    Pay->>O: GET /internal/v1/orders/orderId/payment-context
    O-->>Pay: 200 dữ liệu tiền authoritative
    Note over Pay: Unique orderId, lưu một payment PENDING
    Pay-->>O: 202 paymentId, PENDING
    Note over Pay: Worker commit đúng một debit và SUCCEEDED
    O->>Pay: POST /internal/v1/payments, cùng key và body
    Pay-->>O: Replay 202 snapshot PENDING, Idempotency-Replayed true
    O->>Pay: POST /internal/v1/payments, key khác nhưng cùng dữ liệu
    Pay-->>O: 200 cùng paymentId, SUCCEEDED, không debit lần hai
    O->>Pay: GET /internal/v1/payments/by-order/orderId
    Pay-->>O: 200 trạng thái SUCCEEDED hiện tại
    Pay->>O: POST /internal/v1/orders/orderId/payment-results, eventId cố định
    O-->>Pay: 202 lưu inbox một lần
    Pay->>O: POST /internal/v1/orders/orderId/payment-results, cùng eventId và body
    O-->>Pay: 202 không tạo công việc trùng
    Note over O: Đối soát Payment và CAS CONFIRMING<br/>Chỉ một tiến trình có quyền bắt đầu confirm
    O->>I: POST /internal/v1/inventory/reservations/reservationId/confirm
    I-->>O: 200 CONFIRMED, trừ tồn một lần
    O->>I: Retry confirm cùng key sau mất response hoặc restart
    I-->>O: Replay 200, không trừ tồn tiếp
    Note over O: Lưu CONFIRMED một lần
```

Cùng key nhưng body khác trả 409 IDEMPOTENCY_KEY_REUSED; key khác cùng order nhưng expectedAmount/reservation khác trả 409 BUSINESS_KEY_CONFLICT. Response replay có thể cũ, vì vậy GET dùng để xác định trạng thái hiện tại. Event PaymentSucceeded cũ tới sau REFUNDED chỉ kích hoạt đối soát, không tạo confirm mới.

## 5. Timeout thanh toán và giữ hàng hết hạn

Tiền điều kiện: Order PAYMENT_PENDING, reservation ACTIVE; Payment đã xác minh context. Dùng DELAYED_APPROVE và độ trễ kiểm thử 360 giây, lớn hơn TTL 300 giây. Việc mô phỏng đã bắt đầu trước khi closure nên có thể hoàn tất thành công đến muộn.

```mermaid
sequenceDiagram
    actor C as Client
    participant G as API Gateway
    participant O as Order Service
    participant I as Inventory Service
    participant Pay as Payment Service
    O->>Pay: POST /internal/v1/payments với key ổn định
    Note over Pay: Commit PENDING và bắt đầu mô phỏng, unique orderId
    Pay--xO: Response bị mất, Order gặp HTTP timeout
    Note over O: Lưu PAYMENT_UNKNOWN, không gán FAILED
    O->>Pay: GET /internal/v1/payments/by-order/orderId
    Pay-->>O: 200 UNKNOWN, chưa có kết luận tài chính
    Note over I: Tới expiresAt, expire ACTIVE bằng transaction<br/>Nhả reserved đúng một lần, status EXPIRED
    O->>I: GET /internal/v1/inventory/reservations/by-order/orderId
    I-->>O: 200 EXPIRED
    Note over O: Lưu COMPENSATING, failureCode RESERVATION_EXPIRED<br/>Không phát confirm cho giữ hàng đã hết hạn
    O->>Pay: POST /internal/v1/payments/closures, orderId
    Pay-->>O: 202 UNKNOWN, closureRequested true
    O->>I: POST /internal/v1/inventory/reservations/by-order/orderId/release
    I-->>O: 200 EXPIRED, no-op
    Note over O: Chưa được CANCELLED vì payment chưa rõ
    Note over Pay: Resolver xác định lần mô phỏng đã bắt đầu là SUCCEEDED<br/>Không bắt đầu debit mới sau closure
    Pay->>O: POST /internal/v1/orders/orderId/payment-results, PaymentSucceeded đến muộn
    O-->>Pay: 202 lưu inbox, không chuyển sang CONFIRMING
    O->>Pay: GET /internal/v1/payments/by-order/orderId
    Pay-->>O: 200 SUCCEEDED, closureRequested true
    O->>Pay: POST /internal/v1/payments/paymentId/refunds, ORDER_COMPENSATION
    Note over Pay: Transaction refund toàn bộ một lần, REFUNDED
    Pay-->>O: 200 REFUNDED
    Note over O: Đã xác minh EXPIRED và REFUNDED với closure<br/>Lưu CANCELLED, giữ failureCode RESERVATION_EXPIRED
    C->>G: GET /api/v1/orders/orderId
    G->>O: GET /api/v1/orders/orderId
    O-->>G: 200 CANCELLED
    G-->>C: 200 CANCELLED
```

Nếu resolver xác định FAILED thì không refund, vẫn phải xác minh closure và giải phóng tồn trước khi CANCELLED. Nếu resolver chưa thể kết luận sau ngân sách phục hồi, chuyển MANUAL_REVIEW, giữ cảnh báo; không coi đủ 15 phút là chứng minh đã thất bại.

Timeout ở **confirm** có cách xử lý khác: giữ Order CONFIRMING, GET Inventory. Nếu CONFIRMED thì hoàn tất Order CONFIRMED; nếu EXPIRED/RELEASED dứt điểm thì bù/refund; nếu chưa rõ thì tiếp tục đối soát/manual review. Khách không được hủy trong CONFIRMING, tránh refund song song với xuất kho chưa rõ kết quả.

## 6. Race hủy trước request đến nơi

Khi khách hủy trước khi request reserve/charge tới bên nhận, Order chuyển COMPENSATING bằng transaction rồi dùng **release theo order** và **Payment closure**. Hai action phải tạo tombstone ngay cả khi GET trả 404. Request đến sau tombstone bị chặn; nếu request đã thắng trước, bên nhận trả resource hiện tại để Order tiếp tục giải phóng/refund. Không thể thay hai action này bằng một lần GET thấy chưa có dữ liệu.

Khi nâng cấp RabbitMQ, các cạnh action chuyển thành command và kết quả thành event/outbox/inbox. Các điều kiện chuyển trạng thái, TTL, closure, unique business key và quy tắc timeout vẫn phải giữ nguyên. Việc nâng cấp transport không tự giải quyết concurrency hoặc bảo đảm exactly-once.
