# Quy ước chung API Contract v1

## 1. Phạm vi và quyết định thiết kế

Bộ tài liệu này là đặc tả cho dự án cá nhân phát triển với sự hỗ trợ của Codex, chưa phải API đang chạy. Giai đoạn đầu dùng **REST API giữa các dịch vụ**, Order lưu tiến độ điều phối và công việc cần chạy tiếp trong `order_db`. Worker có thể chạy sau khi trả HTTP, nhưng phải khôi phục được từ database khi restart. Không cần RabbitMQ để chạy baseline.

Giai đoạn sau chuyển các bước điều phối sang RabbitMQ và Saga orchestration; giữ nguyên định danh nghiệp vụ, bất biến và quy tắc chống xử lý trùng. Không dùng transaction xuyên database và không tuyên bố exactly-once.

[Kiến trúc](../architecture/system-architecture.md), README và AGENTS thống nhất baseline REST và mục tiêu RabbitMQ. [Roadmap](../architecture/implementation-roadmap.md) gồm 12 bước tuần tự cho một người phát triển; không triển khai hai luồng REST và RabbitMQ đồng thời cho cùng một action và không tuyên bố toàn bộ contract đã hoàn thành khi mới đạt một bước. Outbox/Inbox tối thiểu là điều kiện bật messaging nghiệp vụ ở bước 8; phần nâng cao của Outbox ở bước 11 không trì hoãn bảo đảm nguyên tử đã quy định.

## 2. Đường dẫn, truy cập và REST

- API công khai dùng `/api/v1`, tài nguyên dạng danh từ số nhiều, JSON `camelCase`, enum `UPPER_SNAKE_CASE`. Action có tác dụng nghiệp vụ dùng POST, không dùng GET để thay đổi dữ liệu.
- Gateway 8080 chỉ cho phép các route công khai của Order và Product được liệt kê bên dưới. `/internal/v1/**` không được route qua Gateway, kể cả khi cấu hình route dịch vụ theo wildcard.
- Nội bộ gọi trực tiếp dịch vụ qua tên service/port: Order 8081, Product 8082, Inventory 8083, Payment 8084. Inventory và Payment không có API công khai trong v1.
- API nội bộ yêu cầu danh tính dịch vụ và phân quyền theo caller; không chỉ dựa vào việc URL có chữ `internal`. Cơ chế opaque bearer token demo được chốt ở mục 8, không có Auth Service riêng và không đưa token thật vào tài liệu.
- Client thao tác đơn thuộc `customerId` của principal đã xác thực. Không nhận `customerId` hoặc header giả danh do client tự khai để quyết định quyền. Gateway và dịch vụ đích xác minh token theo cấu hình phía server.
- `Content-Type: application/json` cho body; `Accept: application/json`. Không nhận JSON hỏng, field không được khai báo hoặc field chỉ được server quản lý. Không có DELETE đơn hàng trong v1; lưu lịch sử qua thao tác hủy.
- Thành công có body `{"data": ...}`; danh sách thêm `meta`. Không bọc lỗi vào HTTP 200. Response có `X-Correlation-ID`; POST tạo resource hoặc công việc có thể có `Location` trỏ tới API truy vấn.

GET không nhận ý định tạo charge/reserve/confirm/hủy từ caller. Riêng GET reservation có thể ghi nhận EXPIRED và nhả lượng giữ đã hết hạn theo deadline có sẵn; đây là chuẩn hóa trạng thái hết hạn mà Inventory phải thực hiện cả khi không có GET, không phải một API mutation mới. GET Order và Payment không tự tạo action nghiệp vụ.

| Công khai qua Gateway | Phương thức |
| --- | --- |
| `/api/v1/orders` | POST, GET |
| `/api/v1/orders/{orderId}` | GET |
| `/api/v1/orders/{orderId}/cancellations` | POST |
| `/api/v1/products` | GET |
| `/api/v1/products/{productId}` | GET |

Danh mục endpoint nội bộ để đối chiếu giữa các tài liệu; mặc định chỉ caller trong bảng được quyền gọi:

| Method | Endpoint | Caller |
| --- | --- | --- |
| POST | `/internal/v1/products/price-quotes` | Order |
| POST | `/internal/v1/inventory/availability` | Order |
| POST | `/internal/v1/inventory/reservations` | Order |
| GET | `/internal/v1/inventory/reservations/{reservationId}` | Order |
| GET | `/internal/v1/inventory/reservations/by-order/{orderId}` | Order |
| POST | `/internal/v1/inventory/reservations/{reservationId}/confirm` | Order |
| POST | `/internal/v1/inventory/reservations/by-order/{orderId}/release` | Order |
| POST | `/internal/v1/inventory/reservations/{reservationId}/returns` | Order |
| POST | `/internal/v1/payments` | Order |
| GET | `/internal/v1/payments/{paymentId}` | Order |
| GET | `/internal/v1/payments/by-order/{orderId}` | Order |
| POST | `/internal/v1/payments/closures` | Order |
| POST | `/internal/v1/payments/{paymentId}/refunds` | Order |
| GET | `/internal/v1/orders/{orderId}/payment-context` | Payment |
| POST | `/internal/v1/orders/{orderId}/payment-results` | Payment |

## 3. Kiểu dữ liệu và giới hạn

| Dữ liệu | Quy ước v1 |
| --- | --- |
| ID resource | UUID v4 dạng chuỗi lowercase `8-4-4-4-12`, server tạo: `orderId`, `productId`, `reservationId`, `paymentId`, `customerId` |
| ID thông báo | `eventId` là UUID v4, tạo một lần cho mỗi kết quả rồi giữ nguyên khi gửi lại |
| Timestamp | UTC, chuỗi ISO 8601 dạng `2026-11-30T03:00:00.000Z`; độ chính xác millisecond |
| Số lượng | JSON integer, `quantity` từ 1 đến 999; một yêu cầu 1..50 sản phẩm khác nhau; không tự gộp dòng trùng |
| Số tiền | JSON integer theo đơn vị đồng VND, từ 0 đến 9,000,000,000,000; không có phần thập phân |
| Tiền tệ | `currency` luôn là `VND`; không nhận ngoại tệ hoặc tự quy đổi |
| Chuỗi | UTF-8; giới hạn riêng theo field; `null` chỉ dùng ở field được ghi rõ nullable |
| Version | `version` là integer tăng đơn điệu trên từng resource khi trạng thái/dữ liệu thay đổi; bắt đầu từ 1 |

Tiền trong Java dùng `long` với kiểm tra tràn khi nhân/cộng hoặc `BigDecimal` scale 0 với kiểm tra chính xác; MySQL dùng `BIGINT` hoặc `DECIMAL(19,0)` kèm ràng buộc miền giá trị. **Không dùng `float`/`double` để lưu hoặc tính tiền**, không làm tròn ngầm. Giá trị vượt giới hạn trả `422 AMOUNT_OUT_OF_RANGE`. JSON `250000.5`, chuỗi `"250000"`, số âm và giá trị bị tràn không phải giá hợp lệ.

`unitPrice` là snapshot giá server lấy từ Product; `lineAmount = unitPrice × quantity`; `totalAmount = tổng lineAmount`. V1 chưa có thuế, phí vận chuyển, giảm giá hay thanh toán một phần. Chấp nhận sản phẩm giá 0, kể cả đơn tổng 0; Payment vẫn tạo giao dịch mô phỏng idempotent. Client chỉ gửi `productId`/`quantity`, không có quyền đặt giá hoặc tổng tiền.

ID ví dụ dùng xuyên bộ tài liệu:

| Tên | Giá trị |
| --- | --- |
| `orderId` | `11111111-1111-4111-8111-111111111111` |
| `productId` | `22222222-2222-4222-8222-222222222222` |
| `reservationId` | `33333333-3333-4333-8333-333333333333` |
| `paymentId` | `44444444-4444-4444-8444-444444444444` |
| `customerId` | `55555555-5555-4555-8555-555555555555` |

## 4. Correlation và idempotency

`X-Correlation-ID` là UUID v4 dùng truy vết, không dùng chống xử lý trùng hay phân quyền. Gateway tạo nếu thiếu; nếu có nhưng sai định dạng trả 400. Dịch vụ nội bộ truyền tiếp giá trị; công việc chạy nền giữ correlation ID gốc của order. Response luôn có header này, kể cả lỗi. Một lần retry HTTP có thể có correlation ID mới nhưng phải giữ idempotency key của thao tác cũ.

`Idempotency-Key` bắt buộc cho mọi POST thay đổi dữ liệu, kể cả hủy, release, confirm, return, closure, refund và callback. Hai POST chỉ đọc là price quote và availability không yêu cầu key. Key gồm 16..128 ký tự ASCII theo `[A-Za-z0-9._:-]+`; không chứa thông tin cá nhân. Ví dụ `order-create-demo-0001`.

- Phạm vi unique: `(callerPrincipal, HTTP method, route template và path ID thực tế, Idempotency-Key)` trong database của bên nhận. Hash payload đã chuẩn hóa, bao gồm mọi field có nghĩa nghiệp vụ; correlation ID không thuộc hash. Các mảng items được chuẩn hóa theo `productId` sau khi đã từ chối dòng trùng.
- Cùng scope/key và cùng payload: phát lại status code, body và Location đã lưu của lần đầu; thêm `Idempotency-Replayed: true`. Đây có thể là snapshot cũ `PENDING`; GET resource để xem trạng thái mới. Không chạy lại tác dụng phụ. Khi replay body lỗi, timestamp/correlationId trong body thuộc kết quả gốc, còn header X-Correlation-ID truy vết attempt hiện tại.
- Cùng scope/key nhưng payload khác: `409 IDEMPOTENCY_KEY_REUSED`. Nếu thao tác đang giữ key mà chưa có kết quả bền vững: `409 REQUEST_IN_PROGRESS`, `Retry-After: 1`; retry cùng key.
- Ghi resource, kết quả idempotency và công việc cần tiếp tục trong transaction cục bộ khi có thể. Lỗi trước khi nhận việc, chưa có tác dụng phụ và chưa lưu kết quả có thể thử lại cùng key. Không lưu 5xx tạm thời thành kết quả bất biến vĩnh viễn.
- Khóa ở bộ nhớ một instance không đủ. Dùng unique constraint và transaction để xử lý đồng thời; không dựa riêng vào Redis có TTL để chống thanh toán trùng.
- Ngoài key, mỗi order chỉ có tối đa một reservation và một payment trong v1, được ràng buộc unique trên `orderId` ở từng database. Key mới không cho phép tạo thêm giao dịch. Không có retry thanh toán bằng một payment mới sau khi `FAILED`.
- Cùng resource nghiệp vụ, key mới và dữ liệu khớp: trả 200 trạng thái hiện tại khi contract cho phép. Dữ liệu khác trả `409 BUSINESS_KEY_CONFLICT`. Thứ tự kiểm tra: replay key cũ trước, sau đó khóa/tìm theo business key, rồi mới xét tạo mới.
- Giữ record idempotency gắn resource, record từ chối reservation và tombstone closure/release suốt vòng đời dữ liệu demo; chưa có tác vụ purge tự động. Key lỗi validation chưa tạo resource giữ tối thiểu 24 giờ nếu được lưu. Thiết kế lưu trữ dài hạn cần thống nhất trước khi thêm cleanup.

Timeout hoặc 5xx sau một POST **không chứng minh thao tác chưa xảy ra**. Truy vấn bằng `orderId`, `reservationId` hoặc `paymentId`, hoặc gửi lại cùng key. Không sinh key/order mới chỉ để tránh timeout. Với thao tác tạo order chưa nhận được ID, retry cùng key để nhận lại `orderId`.

## 5. Phân trang và lỗi

GET danh sách dùng `page` bắt đầu 0, mặc định 0; `size` mặc định 20, từ 1..100. Product sắp xếp cố định `productId ASC`; Order theo `createdAt DESC, orderId DESC`. Không nhận sort tùy ý trong v1. Offset pagination có thể thay đổi khi dữ liệu mới được thêm; không coi là snapshot.

```json
{
  "data": [],
  "meta": { "page": 0, "size": 20, "totalElements": 0, "totalPages": 0 }
}
```

Body lỗi thống nhất; `details` luôn là mảng, có thể rỗng; `field` có thể `null` nếu lỗi không thuộc một field. Không trả stack trace, SQL hoặc bí mật.

```json
{
  "error": {
    "code": "VALIDATION_ERROR",
    "message": "Số lượng phải từ 1 đến 999.",
    "details": [
      { "field": "items[0].quantity", "code": "OUT_OF_RANGE", "message": "Giá trị nhận được là 0." }
    ],
    "timestamp": "2026-11-30T03:00:00.000Z",
    "correlationId": "66666666-6666-4666-8666-666666666666"
  }
}
```

| HTTP | Ý nghĩa và mã `error.code` dùng trong bộ contract |
| --- | --- |
| 200 | Truy vấn hoặc action đã hoàn tất; payment `FAILED` khi GET vẫn là 200 |
| 201 | Reservation mới đã giữ hàng thành công, có Location |
| 202 | Order/payment/cancellation/callback đã nhận bền vững, chưa bảo đảm hoàn tất; có Location nếu có resource truy vấn |
| 400 | `INVALID_JSON`, `VALIDATION_ERROR`, `INVALID_ID`, `INVALID_HEADER`, `IDEMPOTENCY_KEY_REQUIRED`, `UNKNOWN_FIELD` |
| 401 / 403 | `UNAUTHENTICATED` / `FORBIDDEN`; thiếu danh tính / caller không có quyền |
| 404 | `ORDER_NOT_FOUND`, `PRODUCT_NOT_FOUND`, `RESERVATION_NOT_FOUND`, `PAYMENT_NOT_FOUND`, `INVENTORY_NOT_FOUND` |
| 405 / 415 | `METHOD_NOT_ALLOWED` / `UNSUPPORTED_MEDIA_TYPE` |
| 409 | `IDEMPOTENCY_KEY_REUSED`, `REQUEST_IN_PROGRESS`, `BUSINESS_KEY_CONFLICT`, `INSUFFICIENT_STOCK`, `RESERVATION_CLOSED`, `RESERVATION_EXPIRED`, `RESERVATION_STATE_CONFLICT`, `PAYMENT_CLOSED`, `PAYMENT_STATE_CONFLICT`, `ORDER_STATE_CONFLICT`, `CANCELLATION_NOT_ALLOWED`, `EVENT_PAYLOAD_MISMATCH` |
| 422 | `PRODUCT_INACTIVE`, `AMOUNT_MISMATCH`, `AMOUNT_OUT_OF_RANGE`, `ORDER_NOT_PAYABLE`, `RESERVATION_MISMATCH` |
| 429 | `RATE_LIMITED`, có `Retry-After` |
| 500 | `INTERNAL_ERROR`, không lộ chi tiết triển khai |
| 503 | `DEPENDENCY_UNAVAILABLE`, `SERVICE_UNAVAILABLE`; có thể retry có giới hạn |
| 504 | `UPSTREAM_TIMEOUT` do Gateway/proxy; không suy ra nghiệp vụ thất bại |

Mã trạng thái nghiệp vụ trong resource và `failureCode` không phải `error.code`. Ví dụ payment `FAILED` với `failureCode: SIMULATED_DECLINE` là kết quả nghiệp vụ, không phải HTTP 500. `failureCode` nullable nếu chưa có kết luận.

## 6. Nâng cấp RabbitMQ và kiểm tra chéo

Envelope thông báo kết quả và event sau này dùng `eventId`, `eventType`, `schemaVersion` (integer 1), `occurredAt`, `correlationId`, `data`. Payment callback dùng envelope ngay từ REST; các command Inventory hiện dùng request REST tương ứng, chưa tạo queue/binding trong nhiệm vụ này.

Khi nâng cấp: Order dùng outbox; consumer dùng inbox/unique event ID cùng transaction nghiệp vụ, ack sau commit, publisher confirms, retry có giới hạn và DLQ. Các command dự kiến `ReserveInventory`, `ConfirmInventory`, `ReleaseInventory`, `ReturnInventory`, `RequestPayment`, `ClosePayment`, `RefundPayment`; event kết quả `InventoryReserved`, `InventoryRejected`, `InventoryConfirmed`, `InventoryReleased`, `InventoryExpired`, `InventoryReturned`, `PaymentSucceeded`, `PaymentFailed`, `PaymentRefunded`. Event không thay quyền sở hữu dữ liệu hoặc cho phép bỏ bước xác minh kết quả đến muộn.

Tài liệu chi tiết: [Order](order-service.md), [Product](product-service.md), [Inventory](inventory-service.md), [Payment](payment-service.md), [vòng đời đơn](../architecture/order-lifecycle.md), [sequence diagram](../diagrams/order-flow.md). Mọi ví dụ là dữ liệu giả; chỉ thanh toán mô phỏng, không nhận số thẻ hay liên kết nhà cung cấp thanh toán thật.

## 7. Cấu hình mặc định dùng chung

Các giá trị sau đã chốt cho baseline, **tất cả phải cấu hình được** bằng môi trường/cấu hình ngoài code. Tên biến là quy ước thống nhất giữa các dịch vụ, chưa có file runtime hoặc cấu hình Spring trong repository.

| Biến môi trường | Mặc định | Phạm vi và semantics |
| --- | --- | --- |
| `RESERVATION_TTL_SECONDS` | `300` | Inventory tính expiresAt từ thời điểm reserve thành công theo đồng hồ database |
| `HTTP_CONNECT_TIMEOUT_SECONDS` | `1` | Mỗi kết nối HTTP outbound của Gateway/dịch vụ |
| `HTTP_REQUEST_TIMEOUT_SECONDS` | `3` | Tổng deadline một HTTP attempt, bao gồm connect và đọc toàn bộ response, không phải thêm 3 giây sau connect |
| `RETRY_BACKOFF_SECONDS` | `1,2,4` | Tối đa ba retry tự động sau attempt đầu; nghỉ lần lượt 1/2/4 giây, cùng key và payload |
| `RECONCILIATION_INTERVAL_SECONDS` | `5` | Khoảng nghỉ giữa các lần đối soát một công việc chưa rõ kết quả |
| `MANUAL_REVIEW_THRESHOLD_SECONDS` | `900` | 15 phút từ nghĩa vụ xử lý chưa giải quyết lâu nhất; lưu deadline để restart/retry không đặt lại đồng hồ |

- Chấp nhận giá trị dương và danh sách backoff dương; connect timeout không được vượt request timeout. Cấu hình sai phải fail startup thay vì tự đổi sang giá trị im lặng. Các instance cùng vai trò dùng cùng bộ cấu hình trong một test run; ghi cấu hình thực tế vào kết quả.
- Deadline request tính cho từng attempt. Chỉ một tầng sở hữu retry cho action: Order worker cho lời gọi nghiệp vụ, Payment worker cho callback. Gateway không tự retry POST có tác dụng phụ; thư viện HTTP/proxy không được tạo thêm vòng retry ẩn. HTTP client connect/request timeout được cấu hình cả ở Gateway.
- Chỉ retry lỗi kỹ thuật tạm thời, 429 theo Retry-After, hoặc REQUEST_IN_PROGRESS; lỗi nghiệp vụ/validation dứt điểm không bị thử lại như một action mới. Với Retry-After, chờ ít nhất giá trị server yêu cầu và backoff tương ứng; không vượt deadline phục hồi mà âm thầm bỏ qua.
- Sau ngân sách retry thì chuyển sang công việc đối soát lưu bền mỗi 5 giây; không xóa ý định, đổi key hoặc coi là thất bại tài chính. Callback có thể đánh thức việc đối soát sớm nhưng phải deduplicate/khóa cùng worker. Không polling hoặc phát lại nhiều action mâu thuẫn cùng lúc.
- Theo dõi thời điểm phát ý định chưa giải quyết đầu tiên trong tiến độ nội bộ; giữ mốc qua PAYMENT_PENDING/PAYMENT_UNKNOWN/COMPENSATING nếu nghĩa vụ tiền/tồn đó chưa kết thúc. Chỉ xóa mốc khi nghĩa vụ tương ứng đã được xác minh xong. Không đặt lại mốc vì callback, retry, lease mới hoặc restart.
- Đủ 900 giây chưa rõ kết quả thì vào MANUAL_REVIEW, giữ ID/key/bằng chứng và cảnh báo. Có thể tiếp tục thu nhận callback/quan sát chỉ đọc; không tự tạo confirm/refund mới hoặc tự thoát trạng thái nếu chưa có phục hồi được audit. Inventory vẫn hết hạn theo TTL độc lập. Can thiệp tiếp tục đúng resumeState và ghi ngân sách phục hồi mới có audit, không giả lập kết quả cuối.
- TTL 300 giây không kéo dài theo retry hoặc timeout. Khi đổi cấu hình chỉ reservation mới dùng TTL mới; reservation đã lưu giữ expiresAt gốc. Fault test có thể override cấu hình ở môi trường thử riêng; không cho client tự truyền các timeout/TTL này.

## 8. Xác thực và phân quyền demo

### Người dùng và frontend

Không xây dựng Auth Service hoặc endpoint đăng nhập mới. Người vận hành cấp sẵn **opaque bearer token ngẫu nhiên tối thiểu 32 byte** cho hai khách demo. Cấu hình riêng của Gateway, Order và Product ánh xạ SHA-256 của token sang customerId và quyền CUSTOMER; token không tự chứa customerId do client có thể sửa. Không đưa giá trị token/hash thật vào repository.

| Principal ổn định | customerId | Quyền |
| --- | --- | --- |
| `customer:demo-a` | `55555555-5555-4555-8555-555555555555` | Đọc catalog, tạo/xem/hủy đơn của mình |
| `customer:demo-b` | `55555555-5555-4555-8555-555555555556` | Cùng quyền trên đơn của mình |

Tên cấu hình digest người dùng: `DEMO_CUSTOMER_A_TOKEN_SHA256`, `DEMO_CUSTOMER_B_TOKEN_SHA256`. Các mapping customer/principal phải giống nhau ở mọi instance, không đổi khi rotate token; idempotency scope dùng principal ổn định, không dùng token làm principal.

Frontend HTML/CSS/JavaScript thuần có ô nhập token demo, gửi `Authorization: Bearer <opaque-token>` tới Gateway; chỉ giữ trong bộ nhớ trang, không nhúng vào source, URL, localStorage/sessionStorage hoặc file được commit. Reload trang cần nhập lại. Gateway xác minh token, xóa các header giả danh như X-Customer-ID/X-Caller/X-Service-Name rồi chuyển tiếp Authorization người dùng. Order/Product **tự xác minh lại** token bằng mapping của mình, không tin principal header do Gateway hoặc client tùy ý ghi.

Public API trong bảng mục 2 đều cần token CUSTOMER. Order lấy customerId từ mapping, lọc danh sách theo chủ đơn; đơn của người khác trả 404 ORDER_NOT_FOUND như contract. Product công khai chỉ cho đọc. Không có token CUSTOMER được quyền gọi price quote nội bộ, Inventory, Payment, reset hoặc thao tác phục hồi thủ công.

### Danh tính dịch vụ và mạng

Mỗi cặp caller/receiver có token riêng ngoài repository; receiver giữ digest và mapping principal, caller giữ secret để gửi. Không dùng một token chung cho cả hệ thống.

| Secret ở caller | Digest ở receiver | Principal / quyền tại receiver |
| --- | --- | --- |
| `ORDER_TO_PRODUCT_TOKEN` | `ORDER_TO_PRODUCT_TOKEN_SHA256` | service:order; chỉ price-quotes tại Product |
| `ORDER_TO_INVENTORY_TOKEN` | `ORDER_TO_INVENTORY_TOKEN_SHA256` | service:order; chỉ endpoint Inventory trong bảng mục 2 |
| `ORDER_TO_PAYMENT_TOKEN` | `ORDER_TO_PAYMENT_TOKEN_SHA256` | service:order; chỉ endpoint Payment trong bảng mục 2 |
| `PAYMENT_TO_ORDER_TOKEN` | `PAYMENT_TO_ORDER_TOKEN_SHA256` | service:payment; chỉ payment-context/payment-results tại Order |

Dịch vụ thay Authorization người dùng bằng token cặp dịch vụ khi gọi internal API; không chuyển token customer sang nội bộ. Receiver xác minh credential rồi allowlist method/path theo bảng; caller không được quyết định danh tính bằng field/header. Kiểm tra auth trước replay idempotency, cùng principal giữ nguyên qua rotate token và replica. Digest được so sánh theo cách tránh rò rỉ thời gian không cần thiết; thiếu cấu hình bắt buộc phải fail closed, không tự mở anonymous.

Gateway từ chối `/internal/v1/**` bằng 403 FORBIDDEN, không proxy wildcard. Dịch vụ vẫn bảo vệ internal API nếu bị gọi trực tiếp: token thiếu/sai/không được biết trả 401 UNAUTHENTICATED; principal hợp lệ nhưng sai quyền trả 403 FORBIDDEN. Token customer có thể không nằm trong danh sách credential của Inventory/Payment, khi đó trả 401. Không dựa vào CORS hoặc mạng nội bộ để thay kiểm tra này.

Chỉ Gateway/Frontend được mở cho client demo; port dịch vụ/dữ liệu không publish ra mạng ngoài, nếu debug thì bind loopback. CORS chỉ cho origin frontend được cấu hình chính xác, mặc định `http://localhost:3000`; không wildcard. Public preflight chỉ kiểm tra origin/method/header, không thực thi nghiệp vụ; internal API vẫn bị chặn. Cho phép Authorization, Content-Type, Idempotency-Key, X-Correlation-ID; expose Location, X-Correlation-ID, Idempotency-Replayed, Retry-After cho frontend. Không dùng cookie auth trong thiết kế này.

### Giới hạn bảo mật

Đây là cơ chế demo localhost/mạng cô lập được kiểm soát: bearer token tĩnh có thể bị phát lại nếu lộ, HTTP không bảo vệ credential trên đường truyền, token trong bộ nhớ vẫn chịu rủi ro XSS, không có tự cấp/hết hạn/thu hồi tập trung, đăng ký tài khoản hoặc quản trị danh tính production. Người vận hành rotate/revoke bằng cập nhật cấu hình đồng bộ; không đổi principal khiến mất phạm vi idempotency.

Không log Authorization/token/digest, không đưa vào JMeter result hoặc screenshot. Khi cần truyền qua mạng không tin cậy phải thiết kế bảo vệ đường truyền và quản lý credential phù hợp trước; không công khai cấu hình demo này lên Internet hoặc tuyên bố nó là production-ready. Bước hiện tại chỉ ghi thiết kế, chưa tạo token hoặc cấu hình chạy.
