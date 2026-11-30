# Dữ liệu mẫu và reset môi trường thử nghiệm

## 1. Phạm vi và quyền sở hữu

Đây là đặc tả seed cho môi trường demo/test riêng, chưa có SQL, migration hoặc dữ liệu được ghi vào MySQL. Chỉ thanh toán mô phỏng. Áp dụng [common conventions](../api-contracts/common-conventions.md), [Inventory](../api-contracts/inventory-service.md), [Product](../api-contracts/product-service.md) và [roadmap](../architecture/implementation-roadmap.md).

Product seed metadata/giá trong product_db; Inventory seed số lượng trong inventory_db. Cùng một UUID productId ở cả hai bên là định danh qua contract, không phải khóa ngoại xuyên database. Không cho ứng dụng một dịch vụ kết nối database của dịch vụ khác để seed/reset.

## 2. Bộ seed v1 cố định

Giá là integer đồng VND, không float/double; mọi sản phẩm ACTIVE. Description có thể null. Product updatedAt ban đầu là `2026-11-30T02:00:00.000Z`; các timestamp tạo đơn/thanh toán lúc chạy test vẫn theo thời gian server thực tế. Cột priceVersion là version giá; Inventory có version dòng tồn riêng bắt đầu 1.

| productId | name | unitPrice | currency | status | priceVersion | onHandQuantity | reservedQuantity | availableQuantity |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 22222222-2222-4222-8222-222222222222 | Bàn phím demo | 250000 | VND | ACTIVE | 3 | 10 | 0 | 10 |
| 22222222-2222-4222-8222-222222222223 | Chuột demo | 150000 | VND | ACTIVE | 1 | 50 | 0 | 50 |
| 22222222-2222-4222-8222-222222222224 | Tai nghe demo | 500000 | VND | ACTIVE | 1 | 20 | 0 | 20 |
| 22222222-2222-4222-8222-222222222225 | USB demo | 200000 | VND | ACTIVE | 1 | 0 | 0 | 0 |
| 22222222-2222-4222-8222-222222222226 | Lót chuột demo | 50000 | VND | ACTIVE | 1 | 100 | 0 | 100 |

Sản phẩm đầu giữ nguyên productId, tên, giá và priceVersion của ví dụ API hiện tại. Available là giá trị dẫn xuất `onHandQuantity - reservedQuantity`, không ghi một số độc lập có thể lệch. USB vẫn ACTIVE nhưng tồn 0 để phân biệt sản phẩm bán được trong catalog với khả năng giữ hàng tại Inventory.

Seed chỉ được chạy khi môi trường trống hoặc sau reset có kiểm soát. Nếu thấy record cùng UUID nhưng dữ liệu không khớp, dừng báo lỗi; không tự overwrite giá/tồn đang có reservation. Không tự seed lại mỗi lần ứng dụng restart. Nếu chạy lại trên bộ seed nguyên vẹn, xác minh và no-op, không cộng thêm stock.

## 3. Kịch bản 100 đơn đồng thời trên tồn 10

1. Reset về bộ seed v1; không có order/reservation/payment hoặc công việc cũ; ghi runId, cấu hình, số instance, tài nguyên và thời điểm chạy.
2. Dùng Bàn phím demo, quantity 1, scenario APPROVE; 100 yêu cầu tạo **100 đơn độc lập**, mỗi yêu cầu có Idempotency-Key riêng trong cùng principal demo. Ví dụ mẫu key `concurrency-<runId>-order-<index>` với tổng độ dài 16..128 ký tự hợp lệ. Retry một request phải giữ key và body của request đó.
3. Đồng bộ điểm bắt đầu của 100 request bằng kịch bản JMeter. Hệ thống không có fault injection; các reservation thành công được confirm trước TTL 300 giây. Poll order theo contract, không suy ra kết quả cuối từ 202 tạo đơn.
4. Trong điều kiện trên, kỳ vọng **10 CONFIRMED, 90 REJECTED vì INSUFFICIENT_STOCK**; onHand=0, reserved=0, available=0. Có 10 reservation CONFIRMED, 90 REJECTED và 10 payment SUCCEEDED, tổng debit mô phỏng 2500000 VND; các đơn thiếu hàng không phát payment.
5. Nếu xuất hiện timeout chưa rõ kết quả, expiry, DECLINE hoặc MANUAL_REVIEW, lưu bằng chứng và báo run không đạt điều kiện benchmark lý tưởng; không đổi số kỳ vọng bằng cách gán trạng thái giả. Trong mọi run vẫn phải có available >= 0, tối đa 10 đơn xuất thành công chưa được return với tổng quantity <= 10 và tối đa một payment/order.

Đây là kiểm thử cạnh tranh, không tự chứng minh scaling. Kết luận scaling cần so sánh nhiều cấu hình ở bước 10 của roadmap. Sản phẩm USB tồn 0 dùng kiểm thử REJECTED ngay cả một request; đơn gồm USB và sản phẩm còn hàng phải rollback toàn bộ batch reserve.

## 4. Kịch bản trùng khác với 100 đơn độc lập

- Sau reset, gửi 100 lần **cùng principal, key và payload** cho Bàn phím quantity 1. REQUEST_IN_PROGRESS có thể trả 409 trong lúc đang xử lý; retry theo contract. Các kết quả đã nhận phải trỏ cùng orderId; cuối cùng chỉ một order CONFIRMED, một reservation và một payment SUCCEEDED; tồn còn 9, tổng debit 250000 VND.
- Key mới nhưng cùng orderId ở lời gọi Payment/Inventory không được tạo payment/reservation thứ hai. Thử confirm/release/return/refund trùng để xác minh biến đổi số lượng/tiền chỉ xảy ra một lần.
- Sau reset khác, dùng DELAYED_APPROVE và cấu hình độ trễ kiểm thử 360 giây để vượt TTL 300; kết quả đến muộn phải refund, không xuất kho từ reservation đã EXPIRED. Không gộp run này với benchmark 100 APPROVE không lỗi.

## 5. Quy định reset

Reset là thao tác vận hành ngoài API công khai, chỉ dùng database/queue/cache **dành riêng cho demo/test** đã được xác minh tên và môi trường. File này không thực hiện reset. Không thêm endpoint reset vào Gateway, không cấp quyền reset cho token CUSTOMER hoặc token dịch vụ nghiệp vụ.

1. Lưu kết quả và bằng chứng của run cũ, bao gồm nghĩa vụ đang dở. Lỗi có tiền/chưa bù phải được điều tra và ghi nhận; reset không được dùng làm bằng chứng phục hồi hoặc che giấu mất dữ liệu.
2. Ngừng client/JMeter và nhận request mới. Dừng mọi replica Gateway/dịch vụ cùng worker retry, expire, resolver, callback, đối soát và outbox relay. Hủy các kết nối/request đang bay; bảo đảm không còn tiến trình cũ có thể phát lệnh sau reset. Nếu không chứng minh được điều kiện này thì chưa được reset rồi chạy tiếp cùng môi trường.
3. Khi đã dùng RabbitMQ, dừng consumer/producer rồi dọn đúng queue retry/DLQ/main của run demo theo danh sách hạ tầng. Không purge broker dùng chung tùy tiện; không để message cũ quay lại sau khi tombstone/idempotency đã bị xóa.
4. Người phát triển/vận hành reset lần lượt từng dịch vụ bằng công cụ riêng: Order xóa dữ liệu test về đơn, items, tiến độ, job, idempotency, inbox/outbox; Inventory xóa reservation/tombstone/idempotency/job và khôi phục tồn seed; Payment xóa payment/ledger/closure/refund/idempotency/notification/inbox/outbox của test; Product khôi phục catalog seed. Thực hiện qua công cụ/migration reset của từng dịch vụ với quyền vận hành, không cho ứng dụng truy cập xuyên database.
5. Không có transaction reset xuyên dịch vụ: toàn bộ hệ thống giữ trạng thái dừng cho đến khi người vận hành xác minh tất cả dịch vụ reset xong. Nếu một phần thất bại, giữ dừng, sửa và reset lại nhất quán; không mở traffic với nửa bộ dữ liệu cũ.
6. Dọn đúng cache namespace sản phẩm của demo để không giữ giá cũ; không dùng FLUSHALL trên Redis dùng chung. Ghi mốc runId mới để tách log/metrics, không cần xóa toàn bộ monitoring hay lịch sử Git.
7. Xác minh đủ 5 productId ở Product/Inventory, đúng giá/tồn/version, reserved=0, không còn công việc hoặc message cũ. Khởi động lại theo phụ thuộc và kiểm tra auth/readiness trước khi mở traffic.
8. Mỗi run dùng orderId/reservationId/paymentId/eventId mới do server tạo và idempotency key mới; **chỉ UUID sản phẩm và principal demo giữ cố định**. Không phát lại request/callback của run đã reset. Cập nhật cấu hình/credential nếu cần cô lập client cũ; không commit bí mật.

Không reset riêng reservedQuantity về 0 khi reservation ACTIVE vẫn tồn tại, không cộng stock trong khi retry confirm/return còn chạy. Trong vận hành bình thường tuyệt đối không purge tombstone/idempotency theo cách reset test này; quy tắc giữ suốt vòng đời dữ liệu demo vẫn áp dụng cho mỗi run.
