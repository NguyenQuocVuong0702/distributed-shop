# Product Service API v1

Áp dụng [quy ước chung](common-conventions.md). Product Service sở hữu `product_db`; dịch vụ khác chỉ đọc qua API. Hiện chỉ có đặc tả, các endpoint chưa được triển khai.

## 1. Mô hình sản phẩm

| Field | Kiểu và ý nghĩa |
| --- | --- |
| `productId` | UUID v4 |
| `name` | string 1..200 ký tự |
| `description` | string tối đa 2,000 ký tự, nullable |
| `unitPrice` | integer VND theo miền tiền của quy ước chung |
| `currency` | `VND` |
| `status` | `ACTIVE` hoặc `INACTIVE` |
| `priceVersion` | integer từ 1, tăng khi giá thay đổi |
| `updatedAt` | timestamp UTC |

Product không sở hữu tồn kho. Không suy ra khả năng đặt hàng từ `status: ACTIVE`; chỉ Inventory có quyền giữ số lượng. API quản trị thêm/sửa sản phẩm nằm ngoài phạm vi v1 này.

## 2. Danh sách và chi tiết công khai

| Method | Endpoint | Kết quả |
| --- | --- | --- |
| GET | `/api/v1/products?page=0&size=20` | 200, danh sách sản phẩm ACTIVE, phân trang theo quy ước chung |
| GET | `/api/v1/products/{productId}` | 200, một sản phẩm ACTIVE |

Danh sách không có bộ lọc hoặc sort tùy ý trong v1. Chi tiết ID sai trả 400; ID không tồn tại hoặc INACTIVE trả `404 PRODUCT_NOT_FOUND` ra công khai. Đầu vào phân trang sai trả `400 VALIDATION_ERROR`.

Ví dụ GET chi tiết, 200:

```json
{
  "data": {
    "productId": "22222222-2222-4222-8222-222222222222",
    "name": "Bàn phím demo",
    "description": "Sản phẩm dùng cho dự án demo.",
    "unitPrice": 250000,
    "currency": "VND",
    "status": "ACTIVE",
    "priceVersion": 3,
    "updatedAt": "2026-11-30T02:00:00.000Z"
  }
}
```

GET danh sách trả `data` là mảng các object cùng schema trên và `meta` chuẩn. Cache Redis có thể phục vụ danh sách/chi tiết với TTL; giá hiển thị có thể cũ. Frontend phải hiển thị giá chốt trong Order response, không tự áp giá đang cache để thanh toán.

## 3. Chốt dữ liệu và giá cho Order

`POST /internal/v1/products/price-quotes` — chỉ Order được gọi. Đây là truy vấn batch, không thay đổi dữ liệu; không yêu cầu `Idempotency-Key`. Không công khai qua Gateway.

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
        "productName": "Bàn phím demo",
        "quantity": 2,
        "unitPrice": 250000,
        "lineAmount": 500000,
        "priceVersion": 3
      }
    ],
    "currency": "VND",
    "totalAmount": 500000,
    "pricedAt": "2026-11-30T03:00:00.000Z"
  }
}
```

- `items` có 1..50 dòng, ID hợp lệ, không trùng, quantity 1..999; unknown field và giá do caller tự gửi bị từ chối 400.
- Đọc dữ liệu giá từ primary trong một snapshot truy vấn cục bộ; không dùng Redis/read replica trễ để chốt đơn. Trả toàn bộ hoặc lỗi toàn bộ, không trả quote một phần.
- Thiếu sản phẩm trả `404 PRODUCT_NOT_FOUND`; sản phẩm INACTIVE trả `422 PRODUCT_INACTIVE`. Chỉ caller nội bộ nhận phân biệt này.
- Product tính `lineAmount` và `totalAmount`, kiểm tra giới hạn/tràn số; lỗi trả `422 AMOUNT_OUT_OF_RANGE`.
- Order kiểm tra lại phép tính, lưu nguyên snapshot sản phẩm/giá và `pricedAt` trước khi trả 202. Giá chốt là giá tại lần quote tạo đơn đó; không có cam kết giữ giá cho quote chưa được Order lưu, không có quote resource hoặc quote TTL trong v1.
- Quote được phép bị thay đổi ngay sau khi đọc; đơn đã lưu không tự đổi giá. Khi retry tạo order cùng key, Order phát lại snapshot cũ, không quote lại để đổi giá của đơn đã có.
- Product không gọi database Order hoặc Inventory. Product lỗi/timeout trước khi Order lưu đơn trả 503 cho yêu cầu tạo đơn; chưa có order được chấp nhận. Client vẫn phải retry cùng key nếu không biết chắc kết quả HTTP.

## 4. Tiêu chí nghiệm thu contract

Kiểm tra giá 0, giá biên, tổng tiền vượt miền, ID/dòng trùng, sản phẩm INACTIVE, giá thay đổi giữa hai lần đọc và Product không sẵn sàng. Phải chứng minh giá gửi từ client không ảnh hưởng giá chốt và thay đổi catalog không đổi snapshot đơn cũ. Đây là tiêu chí triển khai sau, chưa có test được chạy.

Seed và productId dùng theo [seed-data.md](../database/seed-data.md), đồng bộ ID với Inventory nhưng không truy cập database Inventory. API công khai yêu cầu token CUSTOMER; price-quotes chỉ nhận credential service:order theo common conventions. Timeout/retry outbound nếu có dùng cấu hình chung, không thêm Auth Service hoặc cơ chế giá khác.
