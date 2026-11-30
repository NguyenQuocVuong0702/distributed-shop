# Order Service API v1

Áp dụng [quy ước chung](common-conventions.md) và [vòng đời đơn](../architecture/order-lifecycle.md). Order Service sở hữu `order_db`. Giai đoạn đầu Order điều phối qua REST và công việc lưu bền; RabbitMQ/Saga là bước nâng cấp. Chỉ tạo đặc tả, chưa có ứng dụng chạy được.

## 1. Tạo đơn hàng

`POST /api/v1/orders` — công khai qua Gateway, yêu cầu principal người dùng, `Idempotency-Key`, `X-Correlation-ID` theo quy ước chung.

```json
{
  "items": [
    { "productId": "22222222-2222-4222-8222-222222222222", "quantity": 2 }
  ],
  "simulationScenario": "APPROVE"
}
```

| Field | Validation |
| --- | --- |
| `items` | Bắt buộc, 1..50 dòng, không trùng `productId` |
| `items[].productId` | UUID v4 |
| `items[].quantity` | integer 1..999 |
| `simulationScenario` | Tùy chọn, mặc định `APPROVE`; enum `APPROVE`, `DECLINE`, `DELAYED_APPROVE`, `DELAYED_DECLINE`; chỉ điều khiển mô phỏng |

Không nhận `customerId`, `status`, `unitPrice`, `totalAmount`, `currency`, `reservationId` hoặc `paymentId` trong body tạo đơn. Principal xác định `customerId`. Tất cả field ngoài schema bị từ chối 400, không bỏ qua im lặng.

Order gọi `POST /internal/v1/products/price-quotes`, kiểm tra tổng tiền và lưu snapshot bất biến. Trong một transaction `order_db`, lưu đơn `PENDING`, kết quả idempotency và công việc điều phối. Chỉ sau commit mới trả **202**, `Location: /api/v1/orders/{orderId}`. Chưa giữ hàng hoặc bảo đảm thanh toán khi trả 202.

```json
{
  "data": {
    "orderId": "11111111-1111-4111-8111-111111111111",
    "customerId": "55555555-5555-4555-8555-555555555555",
    "status": "PENDING",
    "items": [
      {
        "productId": "22222222-2222-4222-8222-222222222222",
        "productName": "Bàn phím demo",
        "quantity": 2,
        "unitPrice": 250000,
        "lineAmount": 500000,
        "priceVersion": 3
      }
    ],
    "currency": "VND",
    "totalAmount": 500000,
    "pricedAt": "2026-11-30T03:00:00.000Z",
    "reservationId": null,
    "paymentId": null,
    "cancellationRequested": false,
    "failureCode": null,
    "createdAt": "2026-11-30T03:00:00.000Z",
    "updatedAt": "2026-11-30T03:00:00.000Z",
    "version": 1
  }
}
```

Schema trên là `OrderView` dùng thống nhất cho tạo, chi tiết, danh sách và hủy. `reservationId`, `paymentId`, `failureCode` nullable; các field khác không null. Khi tiến độ thay đổi, `updatedAt` và `version` tăng; snapshot giá, items, customer và total không đổi. Không có API sửa items sau tạo trong v1.

| Trường hợp | HTTP và kết quả |
| --- | --- |
| Nhận bền vững đơn mới | 202 `OrderView` |
| Cùng key/payload | Phát lại 202 và snapshot đầu tiên, không tạo đơn mới |
| Body/ID/header sai, thiếu key | 400 theo quy ước chung |
| Không có sản phẩm / sản phẩm ngừng bán | 404 `PRODUCT_NOT_FOUND` / 422 `PRODUCT_INACTIVE`, chưa nhận đơn |
| Tổng tiền vượt miền | 422 `AMOUNT_OUT_OF_RANGE`, chưa nhận đơn |
| Product không sẵn sàng trước khi lưu đơn | 503 `DEPENDENCY_UNAVAILABLE`, chưa nhận đơn |
| Thiếu hàng sau khi đã trả 202 | GET đơn trả 200 với `status: REJECTED`, không đổi response tạo đơn thành lỗi |
| Key bị dùng cho body khác | 409 `IDEMPOTENCY_KEY_REUSED` |

Request trùng đồng thời được khóa bằng database; không gọi Product lại để thay giá cho đơn đã tồn tại. Timeout ở client sau khi gửi tạo đơn cần retry cùng key; không coi là chưa tạo.

## 2. Xem chi tiết và danh sách

| Method | Endpoint | Quy tắc |
| --- | --- | --- |
| GET | `/api/v1/orders/{orderId}` | 200 `OrderView`; chỉ chủ đơn được đọc |
| GET | `/api/v1/orders?page=0&size=20&status=CONFIRMED` | 200 mảng `OrderView` với `meta`; chỉ đơn của principal hiện tại |

`status` là bộ lọc tùy chọn, chỉ nhận một giá trị thuộc enum Order. Phân trang/sắp xếp theo common conventions. Ví dụ danh sách rỗng:

```json
{
  "data": [],
  "meta": { "page": 0, "size": 20, "totalElements": 0, "totalPages": 0 }
}
```

ID sai trả 400; đơn không tồn tại hoặc thuộc người dùng khác đều trả `404 ORDER_NOT_FOUND` ở API công khai, tránh lộ sự tồn tại. Bộ lọc/phân trang sai trả `400 VALIDATION_ERROR`. GET không tự khởi động thanh toán hoặc đổi trạng thái. Client có thể poll với khoảng nghỉ tối thiểu một giây; không polling dồn dập.

## 3. Hủy đơn hàng

`POST /api/v1/orders/{orderId}/cancellations` — chủ đơn, bắt buộc idempotency key.

```json
{ "reason": "CUSTOMER_REQUESTED" }
```

`reason` bắt buộc và chỉ nhận `CUSTOMER_REQUESTED` trong v1. Không nhận số tiền hoàn, quantity hoặc trạng thái từ client.

- Cho phép nhận hủy khi order ở `PENDING`, `RESERVING`, `PAYMENT_PENDING`, `PAYMENT_UNKNOWN`. Transaction Order lưu `cancellationRequested: true`, `status: COMPENSATING`, `failureCode: CUSTOMER_CANCELLED` và công việc bù, rồi trả **202** `OrderView`, Location tới GET đơn.
- Nếu đã `COMPENSATING` hoặc `CANCELLED`, key mới trả **200** `OrderView` hiện tại, không thay đổi nguyên nhân thất bại trước đó hoặc tạo lần bù mới. Replay key cũ vẫn phát lại status/body đã lưu.
- `CONFIRMING`, `CONFIRMED`, `REJECTED`, `MANUAL_REVIEW` trả **409 `CANCELLATION_NOT_ALLOWED`**. V1 chưa hỗ trợ khách hủy đơn đã xác nhận hoặc trả hàng sau bán.
- Worker phải lưu `CONFIRMING` bằng compare-and-set trước khi phát lệnh xuất kho; thao tác hủy cạnh tranh với bước này trong cùng database Order. Bên chuyển trạng thái thành công trước quyết định; không chấp nhận hủy rồi tiếp tục confirm từ một callback cũ.
- Hủy là yêu cầu, không phải kết quả tức thời. Dùng Payment closure để chặn charge đến muộn, đối soát/refund khi cần và Inventory release theo `orderId` để chặn reserve đến muộn. Chỉ chuyển `CANCELLED` khi các điều kiện kết thúc trong lifecycle đều đạt.

Ví dụ 202, `data` là `OrderView` như ở mục 1, với `status: COMPENSATING`, `cancellationRequested: true`, `failureCode: CUSTOMER_CANCELLED`, `updatedAt`/`version` mới. Snapshot items và tiền giữ nguyên. Nếu timeout lúc hủy, truy vấn đơn hoặc retry cùng key, không giả định đã hủy xong.

## 4. API nội bộ phục vụ Payment

### Thông tin thanh toán do server xác định

`GET /internal/v1/orders/{orderId}/payment-context` — chỉ Payment được gọi; đọc từ dữ liệu có thẩm quyền của Order, không từ database của Payment và không đọc replica trễ.

```json
{
  "data": {
    "orderId": "11111111-1111-4111-8111-111111111111",
    "reservationId": "33333333-3333-4333-8333-333333333333",
    "totalAmount": 500000,
    "currency": "VND",
    "simulationScenario": "APPROVE",
    "paymentAllowed": true,
    "orderVersion": 4
  }
}
```

`reservationId` nullable nếu chưa có. `paymentAllowed` chỉ true khi `PAYMENT_PENDING` hoặc `PAYMENT_UNKNOWN`, reservation đã biết và `cancellationRequested` false. Nếu đơn tồn tại nhưng không được charge, vẫn trả 200 với `paymentAllowed: false`; không thay đổi giá để khớp body caller. Đơn không tồn tại trả 404. Kết quả là snapshot, không khóa toàn cục; Payment closure và unique `orderId` vẫn phải xử lý race hủy/thanh toán.

### Nhận thông báo kết quả mô phỏng

`POST /internal/v1/orders/{orderId}/payment-results` — chỉ Payment được gọi; key ổn định theo `eventId`. Body theo schema trong [Payment Service](payment-service.md#5-thông-báo-kết-quả-cho-order).

Sau khi kiểm tra cấu trúc/path/orderId, Order lưu inbox/công việc đối soát vào `order_db` và trả **202**:

```json
{
  "data": { "eventId": "77777777-7777-4777-8777-777777777777", "accepted": true }
}
```

- 202 chỉ bảo đảm nhận thông báo bền vững, không bảo đảm đơn đã hoàn tất. Cùng `eventId`/body trả lại 202 và không tạo công việc trùng; cùng eventId nhưng body khác trả `409 EVENT_PAYLOAD_MISMATCH` nếu không bị key mismatch phát hiện trước.
- Worker kiểm tra Payment bằng GET theo order, xác nhận `paymentId`, `orderId`, `amount`, `currency` và trạng thái hiện tại. Notification cũ không được đảo `REFUNDED` thành `SUCCEEDED` hoặc mở lại đơn cuối.
- Order chưa biết kết quả thì poll Payment; callback chỉ là tín hiệu giúp tiến trình sớm hơn. Lỗi/mất callback không được làm mất khả năng phục hồi.
- Nếu Payment không phản hồi, giữ bước xử lý/`PAYMENT_UNKNOWN`, không kết luận thất bại. Dùng version/CAS để callback và polling không phát hai lệnh confirm/refund.
- Chỉ chuyển PAYMENT_PENDING sang PAYMENT_UNKNOWN khi chưa rõ payment. Callback/poll không được kéo CONFIRMING, COMPENSATING hoặc MANUAL_REVIEW về PAYMENT_UNKNOWN; tiếp tục đối soát đúng bước đã lưu theo lifecycle.
- API này và payment-context không được công khai qua Gateway.

## 5. Hợp đồng phối hợp và nghiệm thu

Order chỉ gọi API của Product, Inventory, Payment; không truy cập database của họ. Không giữ transaction/khóa database Order mở trong lúc chờ HTTP dịch vụ khác. Mỗi công việc lưu loại action, key ổn định, request snapshot, kết quả và bước chờ đối soát. Sau restart phải tiếp tục đúng action thay vì tạo resource mới. Có thể dùng lease/version để nhiều worker cùng hoạt động; trạng thái `CONFIRMING` phải được lưu trước khi lệnh confirm có thể ra mạng.

Các trường hợp cần nghiệm thu: tạo/hủy trùng, hủy cạnh tranh callback, hủy trước reserve/charge đến muộn, thanh toán timeout, hết hạn reservation, confirm mất response và restart trước/sau mỗi HTTP. State machine và năm sequence diagram là phần bắt buộc của cùng contract.

Cấu hình TTL/timeout/retry/đối soát và auth demo dùng mục 7..8 của common conventions; không tự đặt mặc định khác trong module. Mỗi giai đoạn chỉ công bố phạm vi đã nghiệm thu theo [roadmap](../architecture/implementation-roadmap.md), giữ nguyên schema/10 trạng thái. Credential được xác minh trước khi truy cập order hoặc replay key; không lấy customerId từ body/header tùy ý.
