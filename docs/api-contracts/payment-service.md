# Payment Service API v1 — chỉ mô phỏng

Payment Service sở hữu `payment_db`. Áp dụng [quy ước chung](common-conventions.md). Hiện chỉ có đặc tả, chưa có phần triển khai. **Không tích hợp ngân hàng, ví, thẻ hoặc cổng thanh toán thật**; không nhận số thẻ, tài khoản, mật khẩu hay token thanh toán. Toàn bộ endpoint Payment là nội bộ, không công khai qua Gateway.

## 1. Nguyên tắc và mô hình

- Một `orderId` chỉ có tối đa một `paymentId` và một lần thu tiền mô phỏng. Unique constraint `orderId` tồn tại ngoài idempotency key. Không tạo payment mới để thử lại một order đã FAILED/CLOSED/REFUNDED.
- Số tiền authoritative lấy từ `GET /internal/v1/orders/{orderId}/payment-context`, không đọc database Order và không tin giá/total từ client.
- Cùng key phát lại kết quả đã lưu; key mới cùng order không được thu tiền lần hai. State transition và sổ giao dịch mô phỏng nằm trong transaction `payment_db`.
- `UNKNOWN` là chưa xác định, không phải FAILED. Timeout giữa Order và Payment cũng không tự đổi trạng thái payment thành FAILED.

Schema `PaymentView`:

| Field | Kiểu / quy tắc |
| --- | --- |
| `paymentId`, `orderId` | UUID v4, không null |
| `reservationId` | UUID v4, nullable chỉ với tombstone CLOSED trước khi charge |
| `status` | `PENDING`, `UNKNOWN`, `SUCCEEDED`, `FAILED`, `CLOSED`, `REFUNDED` |
| `amount` | integer VND; nullable chỉ với tombstone CLOSED chưa xác định tiền |
| `currency` | `VND` |
| `closureRequested` | boolean; nếu true thì chặn mọi charge mới cho order |
| `failureCode` | nullable; `SIMULATED_DECLINE` khi FAILED |
| `createdAt`, `updatedAt` | timestamp UTC |
| `completedAt` | nullable khi PENDING/UNKNOWN; thời điểm trạng thái tài chính cuối mới nhất ở các trạng thái còn lại |
| `version` | integer tăng từ 1 |

SUCCEEDED có thể chuyển REFUNDED sau khi closure. FAILED, CLOSED và REFUNDED không được charge lại. Một payment không được tồn tại đồng thời nhiều ledger debit hoặc credit hoàn tiền trùng; unique operation nghiệp vụ vẫn cần thiết khi key khác nhau.

## 2. Yêu cầu thanh toán mô phỏng

`POST /internal/v1/payments` — chỉ Order, bắt buộc `Idempotency-Key`, ví dụ `payment-charge-demo-0001`.

```json
{
  "orderId": "11111111-1111-4111-8111-111111111111",
  "reservationId": "33333333-3333-4333-8333-333333333333",
  "expectedAmount": 500000,
  "currency": "VND"
}
```

### Validation và thứ tự xử lý

1. Xác thực caller, schema/UUID/miền tiền, kiểm tra replay key. `expectedAmount` là integer VND để đối chiếu, không phải quyền chỉ định tiền sẽ thu. Không nhận `simulationScenario` hoặc `status` từ caller Payment; scenario lấy từ context của Order.
2. Tìm business key. Nếu order đã bị closure, key mới trả `409 PAYMENT_CLOSED`; key cũ vẫn chỉ replay snapshot cũ và không phát charge. Nếu payment tồn tại chưa closure, cùng order/reservation/expectedAmount/currency trả 200 hiện tại; khác dữ liệu trả `409 BUSINESS_KEY_CONFLICT`.
3. Nếu chưa có record, gọi payment-context của Order. Không có order trả `404 ORDER_NOT_FOUND`; `paymentAllowed: false` trả `422 ORDER_NOT_PAYABLE`; reservation không khớp trả `422 RESERVATION_MISMATCH`; `expectedAmount` khác `totalAmount` trả `422 AMOUNT_MISMATCH`. Currency ngoài VND là 400 validation. Không thu tiền hoặc tạo FAILED do lỗi validation.
4. Order không sẵn sàng/timeout khi xác minh trả `503 DEPENDENCY_UNAVAILABLE`, chưa nhận charge. Không tự dùng số tiền caller đưa để bỏ bước xác minh.
5. Sau khi lấy context, transaction Payment kiểm tra lại business key/closure dưới khóa, lưu PENDING với `amount = totalAmount`, dữ liệu mô phỏng đã chốt, idempotency và công việc xử lý. Closure đến trong lúc gọi Order phải thắng nếu đã tạo tombstone; không được ghi đè tombstone.
6. Trả **202**, `Location: /internal/v1/payments/{paymentId}`. Worker chỉ bắt đầu mô phỏng khi chưa bị closure; lưu mốc bắt đầu để resolver biết thao tác đang chạy. Không giữ transaction database mở trong lúc gọi REST.

Việc worker kiểm tra closure và đánh dấu bắt đầu phải nguyên tử dưới cùng khóa/business key với closure; không được đọc cờ rồi bắt đầu ở transaction khác mà bỏ kiểm tra lại. Credential cặp dịch vụ và cấu hình HTTP/retry dùng mục 7..8 của common conventions; không forward token customer để gọi payment-context.

Response 202:

```json
{
  "data": {
    "paymentId": "44444444-4444-4444-8444-444444444444",
    "orderId": "11111111-1111-4111-8111-111111111111",
    "reservationId": "33333333-3333-4333-8333-333333333333",
    "status": "PENDING",
    "amount": 500000,
    "currency": "VND",
    "closureRequested": false,
    "failureCode": null,
    "createdAt": "2026-11-30T03:00:01.000Z",
    "updatedAt": "2026-11-30T03:00:01.000Z",
    "completedAt": null,
    "version": 1
  }
}
```

### Kịch bản mô phỏng

| `simulationScenario` lấy từ Order | Kết quả |
| --- | --- |
| `APPROVE` | Worker chuyển SUCCEEDED, amount đúng context |
| `DECLINE` | Worker chuyển FAILED, `failureCode: SIMULATED_DECLINE`, không thu tiền |
| `DELAYED_APPROVE` | Sau khi đã bắt đầu, có thể ở UNKNOWN; resolver sau đó xác định SUCCEEDED |
| `DELAYED_DECLINE` | Sau khi đã bắt đầu, có thể ở UNKNOWN; resolver sau đó xác định FAILED |

Độ trễ mô phỏng do cấu hình môi trường kiểm thử quyết định, baseline đề xuất 30 giây; để kiểm thử hết hạn giữ hàng có thể đặt 360 giây với TTL 300 giây. Không nhận độ trễ tùy ý từ client. Lỗi mạng/restart không cho phép worker thu lại: resolver dựa trên record/ledger mô phỏng đã lưu để tiếp tục đúng thao tác.

Payment FAILED là kết quả nghiệp vụ đã nhận xử lý, không phải 500. Việc timeout không tự chọn kịch bản DECLINE.

## 3. Truy vấn và đối soát

| Method | Endpoint | Kết quả |
| --- | --- | --- |
| GET | `/internal/v1/payments/{paymentId}` | 200 `PaymentView`, không có 404 `PAYMENT_NOT_FOUND` |
| GET | `/internal/v1/payments/by-order/{orderId}` | 200 `PaymentView`, không có 404 `PAYMENT_NOT_FOUND` |

Đọc trạng thái có thẩm quyền từ Payment primary. GET PENDING/UNKNOWN/SUCCEEDED/FAILED/REFUNDED đều 200; Order phải đọc `status`, không diễn giải mọi 200 là thanh toán thành công. 404 sau timeout không chặn được một POST đang bay; retry cùng key hoặc dùng closure theo order nếu cần hủy.

## 4. Đóng khả năng charge và hoàn tiền mô phỏng

### Closure theo order

`POST /internal/v1/payments/closures` — chỉ Order, bắt buộc key.

```json
{
  "orderId": "11111111-1111-4111-8111-111111111111",
  "reason": "ORDER_COMPENSATION"
}
```

`reason` chỉ nhận `ORDER_COMPENSATION`. Closure và tạo payment phải khóa cùng business key `orderId`:

- Chưa có payment: tạo tombstone `CLOSED`, `closureRequested: true`, `reservationId: null`, `amount: null`, currency VND, có paymentId và completedAt; trả **200 `PaymentView`**. POST charge đến sau bị từ chối.
- PENDING nhưng mô phỏng chưa bắt đầu: chuyển CLOSED, giữ dữ liệu amount/reservation đã biết, trả **200**.
- Đang thực thi hoặc UNKNOWN: lưu `closureRequested: true`, không bắt đầu debit mới, trả **202 `PaymentView`** cùng Location. Tác vụ đã bắt đầu có thể kết thúc SUCCEEDED hoặc FAILED; closure không bịa ra kết quả.
- SUCCEEDED/FAILED/CLOSED/REFUNDED: ghi cờ closure nếu chưa có, trả **200** hiện tại. **200 SUCCEEDED vẫn cần refund**, không có nghĩa đã sạch tiền.
- Closure trùng/key khác vẫn không tạo tombstone/payment mới. GET tài chính đến trạng thái xác định trước khi Order kết thúc hủy.

### Refund toàn phần

`POST /internal/v1/payments/{paymentId}/refunds` — chỉ Order, bắt buộc key.

```json
{
  "orderId": "11111111-1111-4111-8111-111111111111",
  "reason": "ORDER_COMPENSATION"
}
```

Không nhận số tiền tự nhập. Yêu cầu orderId khớp, `closureRequested: true`, status SUCCEEDED: refund **toàn bộ amount đúng một lần**, ghi ledger credit và REFUNDED cùng transaction, trả **200 `PaymentView`**, completedAt cập nhật. Đã REFUNDED trả 200 no-op kể cả key mới. Sai orderId hoặc chưa closure/PENDING/UNKNOWN/FAILED/CLOSED trả `409 PAYMENT_STATE_CONFLICT`; ID không có trả 404.

Refund ở v1 là transaction mô phỏng cục bộ, không gọi cổng tiền thật. Nếu response refund bị mất, GET/retry cùng key; lỗi kỹ thuật không được làm mất ý định hoàn. Order ở COMPENSATING/MANUAL_REVIEW cho tới khi xác minh REFUNDED. Không có refund một phần hoặc refund do client công khai trong v1.

Response replay của closure có thể vẫn là SUCCEEDED/PENDING từ trước khi refund/resolver hoàn tất. Chỉ dùng GET hiện tại để quyết định tài chính đã sạch; việc nhận lại snapshot cũ không tạo debit mới hoặc đảo REFUNDED.

## 5. Thông báo kết quả cho Order

Sau transaction kết quả, Payment lưu công việc notification cùng transaction và gọi:

`POST /internal/v1/orders/{orderId}/payment-results`

Header `Idempotency-Key` ổn định theo eventId, ví dụ `payment-result-77777777-7777-4777-8777-777777777777`; `X-Correlation-ID` truyền từ order. Body:

```json
{
  "eventId": "77777777-7777-4777-8777-777777777777",
  "eventType": "PaymentSucceeded",
  "schemaVersion": 1,
  "occurredAt": "2026-11-30T03:00:02.000Z",
  "correlationId": "66666666-6666-4666-8666-666666666666",
  "data": {
    "paymentId": "44444444-4444-4444-8444-444444444444",
    "orderId": "11111111-1111-4111-8111-111111111111",
    "reservationId": "33333333-3333-4333-8333-333333333333",
    "status": "SUCCEEDED",
    "amount": 500000,
    "currency": "VND",
    "failureCode": null,
    "paymentVersion": 2
  }
}
```

| `eventType` | `data.status` | `data.failureCode` |
| --- | --- | --- |
| `PaymentSucceeded` | `SUCCEEDED` | null |
| `PaymentFailed` | `FAILED` | `SIMULATED_DECLINE` |
| `PaymentRefunded` | `REFUNDED` | null |

Không gửi notification thành công/thất bại cho PENDING/UNKNOWN/CLOSED. Các ID phải khớp resource; amount/currency giữ nguyên, schemaVersion chỉ nhận 1. `correlationId` trong body khớp header gốc của công việc. Order trả 202 sau khi lưu inbox bền vững; callback retry giữ eventId/body, không tạo event mới cho mỗi lần gửi. Sai schema trả 400; order không có trả 404; nội dung khác cho cùng eventId trả 409 theo quy ước chung.

Notification có thể trùng, đến muộn hoặc đảo thứ tự. Order đối soát GET Payment, không dùng notification cũ để đảo trạng thái mới; SUCCEEDED đến sau khi đã refund không được xuất kho. Callback không tạo vòng chờ: Order nhận/lưu xong rồi trả HTTP trước khi gọi Payment để đối soát. Payment có thể tiếp tục xử lý dù notification chưa giao được; cần retry bền vững, cảnh báo và polling từ Order làm đường phục hồi.

Giai đoạn RabbitMQ phát cùng envelope từ outbox, Order dùng inbox, không đồng thời nhận hai transport rồi thực thi hai lần. Route/binding chi tiết sẽ thiết kế sau.

## 6. Tiêu chí nghiệm thu

Phải kiểm tra cùng key/cùng payload, cùng key/khác payload, key khác/cùng order, hai POST đồng thời, expectedAmount giả, Order unavailable, closure trước/sau POST, timeout sau debit, refund mất response, notification trùng/đảo thứ tự và thành công đến sau reservation hết hạn. Kết quả phải có tối đa một debit và một full refund trên mỗi order, không có CANCELLED khi tiền vẫn PENDING/UNKNOWN/SUCCEEDED chưa hoàn. Đây là tiêu chí thiết kế, chưa chạy test nghiệp vụ.
