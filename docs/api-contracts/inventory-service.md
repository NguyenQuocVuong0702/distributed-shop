# Inventory Service API v1

Inventory Service sở hữu `inventory_db`. Áp dụng [quy ước chung](common-conventions.md), hiện chưa có phần triển khai. Tất cả endpoint bên dưới là **nội bộ**, không công khai qua Gateway. Giai đoạn đầu Order gọi REST; sau này các action tương ứng được vận chuyển bằng command RabbitMQ, vẫn giữ business key và bất biến.

## 1. Dữ liệu và bất biến tồn kho

Với từng `productId`:

- `onHandQuantity`: integer không âm, lượng hàng vật lý chưa xuất.
- `reservedQuantity`: integer không âm, tổng lượng thuộc reservation ACTIVE chưa được nhả/confirm.
- `availableQuantity = onHandQuantity - reservedQuantity >= 0`.
- Giới hạn lưu trữ số lượng tồn: 0..2,147,483,647; mọi cập nhật phải kiểm tra tràn và miền giá trị. `quantity` mỗi dòng yêu cầu vẫn là 1..999 theo common conventions.

| Thao tác | Biến đổi nguyên tử cho mỗi dòng |
| --- | --- |
| Reserve | Kiểm tra available >= quantity, tăng reserved |
| Confirm | Giảm onHand và reserved cùng quantity |
| Release / Expire | Giảm reserved, giữ nguyên onHand |
| Return sau confirm | Tăng onHand, reserved không đổi |

Batch 1..50 sản phẩm phải **tất cả hoặc không gì cả**, không giữ một phần. Inventory khóa các dòng theo thứ tự `productId` nhất quán, hoặc dùng cập nhật có điều kiện/version cùng transaction; constraint và kết quả affected rows phải bảo đảm không âm. Kiểm tra tồn bằng GET/availability trước đó chỉ để hiển thị, không thay thế kiểm tra tại transaction reserve. Không dùng Redis làm nguồn quyết định tồn kho.

Mỗi order có tối đa một reservation, kể cả bị từ chối hoặc đã kết thúc. Unique `orderId`, unique `reservationId`, idempotency record và thay đổi tồn nằm trong `inventory_db`; không truy vấn bảng Order/Product. Chưa có API nhập kho hoặc thêm SKU trong phạm vi tài liệu này; dữ liệu demo sẽ được seed ở nhiệm vụ triển khai.

## 2. Kiểm tra tồn kho

`POST /internal/v1/inventory/availability` — chỉ Order; truy vấn không tác dụng phụ, không yêu cầu key.

Request:

```json
{
  "items": [
    { "productId": "22222222-2222-4222-8222-222222222222", "quantity": 2 }
  ]
}
```

Response 200:

```json
{
  "data": {
    "items": [
      {
        "productId": "22222222-2222-4222-8222-222222222222",
        "requestedQuantity": 2,
        "availableQuantity": 10,
        "sufficient": true
      }
    ],
    "checkedAt": "2026-11-30T03:00:00.000Z"
  }
}
```

Validation theo common conventions. SKU không có inventory trả `404 INVENTORY_NOT_FOUND`, không tự hiểu là stock 0. Availability toàn bộ đọc từ primary; kết quả có thể thay đổi ngay sau response. Kiểm tra thiếu hàng vẫn trả 200 với `sufficient: false`, không phải lỗi tạo reservation.

## 3. Giữ hàng và truy vấn reservation

`POST /internal/v1/inventory/reservations` — chỉ Order, bắt buộc key, ví dụ `inventory-reserve-demo-0001`.

```json
{
  "orderId": "11111111-1111-4111-8111-111111111111",
  "items": [
    { "productId": "22222222-2222-4222-8222-222222222222", "quantity": 2 }
  ]
}
```

TTL do Inventory cấu hình, baseline **300 giây** từ thời điểm reserve thành công theo đồng hồ database Inventory. Không nhận `reservationId`, `expiresAt` hoặc TTL do client tự đặt. Đồng bộ đồng hồ các host; Inventory là bên có thẩm quyền quyết định hết hạn.

Biến chuẩn là RESERVATION_TTL_SECONDS; toàn bộ mặc định và semantics ở mục 7 của common conventions. Khi thay cấu hình, không viết lại expiresAt của reservation đã tồn tại. Seed dùng [productId cố định](../database/seed-data.md); không seed/reset riêng kho trong khi Order/Payment vẫn có tiến trình cũ.

Response **201**, `Location: /internal/v1/inventory/reservations/{reservationId}`:

```json
{
  "data": {
    "reservationId": "33333333-3333-4333-8333-333333333333",
    "orderId": "11111111-1111-4111-8111-111111111111",
    "status": "ACTIVE",
    "items": [
      { "productId": "22222222-2222-4222-8222-222222222222", "quantity": 2 }
    ],
    "expiresAt": "2026-11-30T03:05:00.000Z",
    "failureCode": null,
    "createdAt": "2026-11-30T03:00:00.000Z",
    "updatedAt": "2026-11-30T03:00:00.000Z",
    "version": 1
  }
}
```

Schema trên là `ReservationView`. `expiresAt` nullable với record chưa từng giữ hàng; nếu đã giữ hàng thì giữ lại deadline gốc kể cả khi kết thúc. `failureCode` nullable, chỉ `INSUFFICIENT_STOCK` cho REJECTED. `items` chỉ rỗng đối với tombstone release tạo trước reserve.

| Method | Endpoint | Response |
| --- | --- | --- |
| GET | `/internal/v1/inventory/reservations/{reservationId}` | 200 `ReservationView`, không có trả 404 `RESERVATION_NOT_FOUND` |
| GET | `/internal/v1/inventory/reservations/by-order/{orderId}` | 200 `ReservationView`, không có trả 404 `RESERVATION_NOT_FOUND` |

Các route tĩnh `by-order` phải được phân biệt với ID. Query phải phản ánh trạng thái có thẩm quyền; nếu ACTIVE nhưng deadline đã qua, chuyển EXPIRED và nhả tồn trong transaction trước khi trả. Chưa có record không chứng minh request đang bay sẽ không tới; muốn chặn late reserve phải dùng release theo order.

### Thiếu hàng và yêu cầu trùng

- Reserve không đủ tồn trả **409 `INSUFFICIENT_STOCK`**, không thay đổi lượng hàng. Lưu reservation REJECTED và request fingerprint bền vững theo order, `expiresAt: null`. Error `details` dùng field/code/message chuẩn, có thông tin `reservationId` trong message để hỗ trợ debug; caller có thể GET theo order để nhận record đầy đủ.
- ID/quantity/dòng trùng sai trả 400; SKU chưa có inventory trả 404, chưa ghi REJECTED do thiếu hàng. Order retry lỗi dữ liệu/cấu hình theo ngân sách rồi MANUAL_REVIEW, không tự coi là thiếu hàng.
- Cùng key/payload phát lại response ban đầu, kể cả ACTIVE snapshot đã cũ. Order phải GET trạng thái hiện tại khi đối soát, trước khi dựa vào một response replay để tiếp tục thanh toán.
- Key mới, cùng order/items và reservation ACTIVE/CONFIRMED: trả 200 resource hiện tại, không tăng reserved lần hai. Khác items trả `409 BUSINESS_KEY_CONFLICT`.
- Key mới, cùng order đã REJECTED: trả lại 409 INSUFFICIENT_STOCK, không thử giữ lại khi kho vừa được bổ sung. Order mới mới có vòng đặt hàng mới.
- Order đã RELEASED/EXPIRED/RETURNED hoặc có tombstone: trả `409 RESERVATION_CLOSED`; không mở lại reservation. Một order chỉ có một vòng reserve trong v1.

## 4. Xác nhận xuất kho

`POST /internal/v1/inventory/reservations/{reservationId}/confirm` — chỉ Order, bắt buộc key.

```json
{ "orderId": "11111111-1111-4111-8111-111111111111" }
```

Inventory kiểm tra ID khớp order và trạng thái dưới khóa transaction:

- ACTIVE và thời điểm hiện tại **nhỏ hơn** expiresAt: trừ onHand/reserved đúng một lần, chuyển CONFIRMED, trả **200 `ReservationView`**.
- ACTIVE nhưng thời điểm hiện tại >= expiresAt: nhả reserved, chuyển EXPIRED, trả **409 `RESERVATION_EXPIRED`**; GET sau đó thấy EXPIRED.
- Đã CONFIRMED: 200 trạng thái hiện tại, không trừ tiếp, dù key khác.
- RELEASED/RETURNED/REJECTED: `409 RESERVATION_STATE_CONFLICT`; EXPIRED trả 409 RESERVATION_EXPIRED. OrderId không khớp trả `422 RESERVATION_MISMATCH`.

Worker expire và action confirm/release phải khóa cùng reservation và các dòng tồn theo cùng quy tắc. Bên thắng transaction quyết định; không thể vừa EXPIRED vừa CONFIRMED. Confirm bị timeout cần GET/retry cùng key; không refund ngay nếu chưa biết hàng đã xuất hay chưa.

Replay response confirm có thể vẫn chứa CONFIRMED từ trước một lần return đã được audit. Response replay không phải bằng chứng trạng thái hiện tại; Order phải GET khi đối soát trước khi kết luận trạng thái cuối.

## 5. Giải phóng giữ hàng và chặn reserve đến muộn

`POST /internal/v1/inventory/reservations/by-order/{orderId}/release` — chỉ Order, bắt buộc key, không cần biết reservationId.

```json
{ "reason": "ORDER_COMPENSATION" }
```

`reason` chỉ nhận `ORDER_COMPENSATION` trong v1. Khi chưa tồn tại reservation, Inventory tạo record RELEASED với ID mới, `items: []`, `expiresAt: null`, `failureCode: null`. Record này là **tombstone**, khóa business key order để reserve đến sau bị từ chối. Release và reserve cạnh tranh phải được tuần tự hóa qua unique orderId và transaction.

- ACTIVE: nhả reserved đúng một lần, chuyển RELEASED, hoặc EXPIRED nếu deadline đã qua.
- RELEASED/EXPIRED/RETURNED/REJECTED: no-op trả **200 `ReservationView`**; không tăng onHand hoặc giảm reserved lần nữa.
- CONFIRMED: **409 `RESERVATION_STATE_CONFLICT`**; hàng đã xuất, không thể coi là vừa nhả giữ hàng. Cần đối soát/manual review hoặc thao tác return được kiểm soát.
- Chưa có record: tạo tombstone và trả **200**, đúng semantics action hoàn tất; không trả 404.

TTL hết hạn được xử lý bởi worker Inventory và kiểm tra deadline ngay tại các action/query, không chỉ dựa vào worker chạy đúng giờ. Không gia hạn reservation trong v1. Order biết hết hạn qua query REST; event `InventoryExpired` bổ sung ở giai đoạn RabbitMQ.

## 6. Hoàn tồn sau xuất kho

`POST /internal/v1/inventory/reservations/{reservationId}/returns` — chỉ Order trong tiến trình phục hồi được audit, bắt buộc key. Không phải API cho khách tự trả hàng.

```json
{
  "orderId": "11111111-1111-4111-8111-111111111111",
  "reason": "ORDER_COMPENSATION"
}
```

Chỉ hoàn **toàn bộ items của reservation**, không nhận quantity do caller tự thay đổi. CONFIRMED -> RETURNED bằng transaction tăng onHand đúng một lần, trả **200 `ReservationView`**. RETURNED -> 200 no-op. ACTIVE/RELEASED/EXPIRED/REJECTED trả `409 RESERVATION_STATE_CONFLICT`; ID không có trả 404; orderId sai trả 422 RESERVATION_MISMATCH. Không được cộng tồn từ một reservation chưa từng confirm.

Trong luồng tự động bình thường, khi confirm chưa rõ kết quả, Order giữ CONFIRMING để đối soát. Nếu phát hiện CONFIRMED trong một tiến trình bù đã có dấu hiệu mâu thuẫn, Order vào MANUAL_REVIEW trước khi quyết định return; sau khi quyết định phục hồi có audit, tiếp tục COMPENSATING và kiểm tra cả tiền lẫn tồn rồi mới CANCELLED.

## 7. Trạng thái và nghiệm thu

Luồng hợp lệ: tạo -> ACTIVE hoặc REJECTED; ACTIVE -> CONFIRMED/RELEASED/EXPIRED; CONFIRMED -> RETURNED. Tombstone có thể được tạo trực tiếp RELEASED. Các trạng thái RELEASED, EXPIRED, RETURNED, REJECTED không mở lại. Chống trùng dựa cả idempotency key, unique orderId và trạng thái, không chỉ so sánh request ID.

Cần nghiệm thu đặt hàng đồng thời không bán vượt tồn, batch rollback toàn bộ, reserve/release cạnh tranh, deadline bằng đúng thời điểm confirm, confirm/expire cạnh tranh, return trùng và reserve đến sau tombstone. Các kịch bản là yêu cầu kiểm thử sau này; chưa chạy integration/concurrency test trong nhiệm vụ tài liệu.
