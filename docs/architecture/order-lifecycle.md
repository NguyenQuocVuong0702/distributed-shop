# Vòng đời đơn hàng v1

## 1. Phạm vi và mô hình xử lý

Áp dụng [quy ước chung](../api-contracts/common-conventions.md). Baseline dùng REST, lưu trạng thái và công việc điều phối trong `order_db`; bước 8 nâng cấp RabbitMQ/Saga Orchestration với Outbox/Inbox tối thiểu mà không đổi bất biến nghiệp vụ. Phần nâng cao ở bước 11 tiếp tục hoàn thiện Outbox. Tài liệu kiến trúc nền thống nhất với [roadmap 12 bước tuần tự](implementation-roadmap.md).

Mỗi dịch vụ chỉ transaction database của mình. Không thể dùng một HTTP timeout hay một lần GET không tìm thấy làm bằng chứng chắc chắn rằng yêu cầu đang bay trên mạng sẽ không được thực thi. Cần idempotency, business key và thao tác đóng theo order để xử lý yêu cầu đến muộn.

## 2. Trạng thái Order

| `status` | Ý nghĩa và điều kiện |
| --- | --- |
| `PENDING` | Order cùng snapshot giá và công việc đã được lưu; chưa phát giữ hàng |
| `RESERVING` | Đang reserve hoặc đối soát request reserve chưa rõ kết quả |
| `PAYMENT_PENDING` | Đã biết reservation ACTIVE; lưu ý định gọi Payment; payment chưa có kết quả cuối |
| `PAYMENT_UNKNOWN` | Order không xác định được kết quả payment do timeout, lỗi kỹ thuật hoặc Payment UNKNOWN |
| `CONFIRMING` | Payment SUCCEEDED đã được xác minh; Order đã chiếm quyền hoàn tất trước hủy; đang confirm/đối soát xuất kho |
| `COMPENSATING` | Đang chặn charge/reserve đến muộn, giải phóng giữ hàng và hoàn tiền nếu có |
| `MANUAL_REVIEW` | Chưa thể tự kết luận sau ngân sách retry/đối soát; lưu bước trước đó, không phải thất bại tài chính đã kết thúc |
| `CONFIRMED` | Cuối thành công: payment SUCCEEDED và reservation CONFIRMED đã được xác minh |
| `REJECTED` | Cuối từ chối thiếu hàng: reserve trả từ chối bền vững, không giữ hàng và chưa phát yêu cầu payment |
| `CANCELLED` | Cuối hủy: đã xác minh không còn hàng giữ/xuất chưa hoàn và không còn tiền thu chưa hoàn hoặc charge đang chờ |

Trạng thái thành phần giữ nguyên từ contract của chủ sở hữu:

- Inventory: `ACTIVE`, `CONFIRMED`, `RELEASED`, `EXPIRED`, `RETURNED`, `REJECTED`.
- Payment: `PENDING`, `UNKNOWN`, `SUCCEEDED`, `FAILED`, `CLOSED`, `REFUNDED`; `closureRequested` là cờ chặn tạo/tiếp tục charge mới, không thay bằng chứng kết quả tài chính.
- `CONFIRMED` của Order nghĩa là hoàn tất đơn ở phạm vi demo; `CONFIRMED` của Inventory nghĩa là đã trừ tồn vật lý. Không có vận chuyển/giao hàng trong v1.

## 3. Chuyển trạng thái hợp lệ

| Từ | Sang | Điều kiện và tác dụng |
| --- | --- | --- |
| Chưa có order | `PENDING` | Validation/quote thành công, lưu đơn + idempotency + công việc cùng transaction |
| `PENDING` | `RESERVING` | Worker nhận bước giữ hàng và lưu ý định trước HTTP |
| `RESERVING` | `PAYMENT_PENDING` | Reservation ACTIVE, đúng order/items, lưu ID và ý định payment trước khi gửi |
| `RESERVING` | `REJECTED` | Reservation REJECTED vì INSUFFICIENT_STOCK, chưa từng phát charge; không còn request có thể tạo reservation khác |
| `PAYMENT_PENDING` | `PAYMENT_UNKNOWN` | Mất response/5xx không đối soát được hoặc Payment UNKNOWN |
| `PAYMENT_UNKNOWN` | `PAYMENT_PENDING` | Đối soát thấy Payment PENDING và tiếp tục chờ; không tạo payment khác |
| `PAYMENT_PENDING`, `PAYMENT_UNKNOWN` | `CONFIRMING` | Payment SUCCEEDED hợp lệ; CAS kiểm tra chưa nhận hủy, lưu bước confirm trước khi gửi |
| `PAYMENT_PENDING`, `PAYMENT_UNKNOWN` | `COMPENSATING` | Payment FAILED/CLOSED, lỗi validation không thể phục hồi hoặc biết reservation đã hết hạn |
| `PENDING`, `RESERVING`, `PAYMENT_PENDING`, `PAYMENT_UNKNOWN` | `COMPENSATING` | Nhận yêu cầu khách hủy; hoặc biết reservation hết hạn trước khi bắt đầu confirm |
| `CONFIRMING` | `CONFIRMED` | GET/response đáng tin xác nhận reservation CONFIRMED, payment SUCCEEDED đúng tổng tiền |
| `CONFIRMING` | `COMPENSATING` | Confirm bị từ chối dứt điểm, GET xác minh EXPIRED/RELEASED và không thể xuất kho; cần refund nếu đã thu tiền |
| `COMPENSATING` | `CANCELLED` | Đạt mọi điều kiện kết thúc bù ở mục 5 |
| Bước xử lý bất kỳ | `MANUAL_REVIEW` | Vượt ngân sách phục hồi hoặc bằng chứng mâu thuẫn; giữ `resumeState` nội bộ và toàn bộ ID/key |
| `MANUAL_REVIEW` | Bước xử lý đã lưu | Can thiệp có audit, xác minh lại trạng thái dịch vụ; không trực tiếp gán trạng thái cuối thiếu bằng chứng |

Không cho chuyển từ `CONFIRMED`, `REJECTED`, `CANCELLED` sang trạng thái khác trong v1. Event trùng/cũ chỉ được ghi nhận hoặc bỏ qua có kiểm soát, không mở lại đơn. Nếu chứng cứ mâu thuẫn với đơn cuối, tạo cảnh báo/sự cố để can thiệp, không âm thầm sửa lịch sử.

Mọi chuyển trạng thái dùng khóa hoặc compare-and-set theo state/version dự kiến trong `order_db`, không ghi đè mù từ kết quả HTTP đến muộn. Ví dụ reserve bị từ chối sau khi khách đã đưa đơn sang COMPENSATING thì tiếp tục bù và đóng late charge/reserve, không chuyển ngược sang REJECTED. Cùng một bước có thể được retry, nhưng không tạo công việc mới để vượt qua quyết định hủy đã lưu.

## 4. Mermaid State Diagram

```mermaid
stateDiagram-v2
    [*] --> PENDING: Đơn và công việc đã commit
    PENDING --> RESERVING: Bắt đầu giữ hàng
    RESERVING --> PAYMENT_PENDING: Reservation ACTIVE
    RESERVING --> REJECTED: Từ chối thiếu hàng bền vững
    PAYMENT_PENDING --> PAYMENT_UNKNOWN: Kết quả chưa xác định
    PAYMENT_UNKNOWN --> PAYMENT_PENDING: Đối soát thấy PENDING
    PAYMENT_PENDING --> CONFIRMING: SUCCEEDED và CAS thắng trước hủy
    PAYMENT_UNKNOWN --> CONFIRMING: SUCCEEDED và CAS thắng trước hủy
    PENDING --> COMPENSATING: Nhận hủy
    RESERVING --> COMPENSATING: Nhận hủy hoặc hết hạn
    PAYMENT_PENDING --> COMPENSATING: FAILED hoặc hủy hoặc hết hạn
    PAYMENT_UNKNOWN --> COMPENSATING: Hủy hoặc hết hạn hoặc đã rõ FAILED
    CONFIRMING --> CONFIRMED: Xuất kho CONFIRMED đã xác minh
    CONFIRMING --> COMPENSATING: Xác minh confirm bị từ chối dứt điểm
    COMPENSATING --> CANCELLED: Đã đóng charge và bù hoàn tất
    PENDING --> MANUAL_REVIEW: Cạn ngân sách phục hồi
    RESERVING --> MANUAL_REVIEW: Chưa đối soát được
    PAYMENT_PENDING --> MANUAL_REVIEW: Chưa đối soát được
    PAYMENT_UNKNOWN --> MANUAL_REVIEW: Chưa đối soát được
    CONFIRMING --> MANUAL_REVIEW: Chưa đối soát được xuất kho
    COMPENSATING --> MANUAL_REVIEW: Bù chưa hoàn tất
    MANUAL_REVIEW --> PENDING: Khôi phục đúng resumeState
    MANUAL_REVIEW --> RESERVING: Khôi phục đúng resumeState
    MANUAL_REVIEW --> PAYMENT_PENDING: Khôi phục đúng resumeState
    MANUAL_REVIEW --> PAYMENT_UNKNOWN: Khôi phục đúng resumeState
    MANUAL_REVIEW --> CONFIRMING: Khôi phục đúng resumeState
    MANUAL_REVIEW --> COMPENSATING: Khôi phục đúng resumeState
    CONFIRMED --> [*]
    REJECTED --> [*]
    CANCELLED --> [*]
```

Các cạnh MANUAL_REVIEW chỉ cho phép trở lại `resumeState` đã lưu, không phải lựa chọn tùy ý. Retry tại cùng bước không cần đổi `status`, nhưng phải lưu attempt, thời gian thử tiếp và lỗi kỹ thuật riêng.

## 5. Quy trình bù và điều kiện kết thúc

1. Transaction Order chuyển `COMPENSATING`; không phát command confirm mới. Nếu Order đã `CONFIRMING`, yêu cầu khách hủy phải bị từ chối, không chạy bù song song với một confirm chưa rõ kết quả.
2. Gọi `POST /internal/v1/payments/closures` theo `orderId`. Nếu chưa có payment, Payment tạo tombstone CLOSED; nếu request charge đã đến trước, closure khóa cùng business key và ghi `closureRequested: true`. GET 404 một mình không thay được thao tác này.
3. Gọi `POST /internal/v1/inventory/reservations/by-order/{orderId}/release`. Nếu chưa reserve, tạo tombstone RELEASED; nếu ACTIVE, giải phóng; nếu EXPIRED/RELEASED/REJECTED, no-op. Yêu cầu reserve đến sau tombstone không được giữ hàng lại.
4. Đối soát Payment. Nếu PENDING/UNKNOWN vẫn chờ kết quả, dù reservation đã hết hạn/được nhả. Nếu SUCCEEDED, gọi `POST /internal/v1/payments/{paymentId}/refunds` cho toàn bộ số tiền mô phỏng. Nếu FAILED/CLOSED/REFUNDED, tài chính đã sạch.
5. Nếu phát hiện Inventory CONFIRMED khi tiến trình cho rằng chưa xuất kho, không coi release 409 là thành công. Chuyển MANUAL_REVIEW để xác minh; nếu quyết định bù hàng đã xuất, dùng endpoint `returns` toàn bộ đúng một lần và xác minh RETURNED. Không vừa xuất kho thành công vừa gắn đơn CANCELLED mà bỏ qua hoàn tồn.
6. Chỉ lưu CANCELLED khi đã xác minh reservation thuộc tập RELEASED/EXPIRED/RETURNED/REJECTED (tombstone có tác dụng chặn late reserve), Payment có `closureRequested: true` và thuộc FAILED/CLOSED/REFUNDED. Không còn action confirm được phép phát, và không còn payment đang PENDING/UNKNOWN/SUCCEEDED chưa hoàn.

Một reservation ACTIVE đã hết hạn theo đồng hồ Inventory có thể được giải phóng ngay cả khi Payment chưa rõ kết quả. Điều đó không kết luận tài chính thất bại: charge thành công đến muộn phải được refund, không cố giữ lại số hàng đã được bán cho đơn khác.

## 6. Phân loại lỗi và thời hạn

| Loại | Ví dụ | Cách xử lý |
| --- | --- | --- |
| Lỗi nghiệp vụ xác định | Thiếu hàng; SIMULATED_DECLINE; reservation đã hết hạn | REJECTED nếu thiếu hàng trước payment; các trường hợp còn lại bù rồi CANCELLED |
| Lỗi kỹ thuật | 503, lỗi kết nối, worker restart, callback chưa tới | Retry giới hạn bằng cùng key, giữ tiến độ, đối soát; không tự gán FAILED |
| Chưa xác định | Timeout sau POST payment hoặc confirm; Payment UNKNOWN | PAYMENT_UNKNOWN hoặc giữ CONFIRMING; query/retry đúng thao tác, không trả kết luận cuối |
| Mâu thuẫn/chưa phục hồi | Refund chưa xong; dữ liệu ID/tiền không khớp; cạn retry | MANUAL_REVIEW, giữ cảnh báo và audit |

`failureCode` của Order nullable; giá trị v1: `INSUFFICIENT_STOCK`, `SIMULATED_DECLINE`, `RESERVATION_EXPIRED`, `CUSTOMER_CANCELLED`, `PAYMENT_VALIDATION_FAILED`, `PAYMENT_CLOSED`, `INVENTORY_CONFIRM_REJECTED`. Đây là nguyên nhân nghiệp vụ đầu tiên dẫn tới từ chối/bù; không ghi đè chỉ vì retry lỗi kỹ thuật. Nếu chỉ có lỗi kỹ thuật chưa rõ kết quả thì giữ null, lưu lỗi kỹ thuật trong tiến độ nội bộ.

Đã chốt mặc định cấu hình được: reservation TTL 300 giây; connect timeout 1 giây; request timeout tổng một attempt 3 giây; backoff 1/2/4 giây (ba retry sau lần đầu), sau đó đối soát mỗi 5 giây. MANUAL_REVIEW sau 900 giây (15 phút) từ nghĩa vụ chưa giải quyết lâu nhất, lưu mốc qua retry/restart. Không chạy đồng thời retry và đối soát cho cùng action mà thiếu khóa/lease. Ngưỡng 15 phút **không phải** bằng chứng charge đã thất bại. Tên biến, phạm vi, cách override và cách phục hồi có audit theo mục 7 của common conventions.

## 7. Những điểm cần rà soát trước triển khai

- Inventory: thao tác batch reservation nguyên tử, tombstone trước reserve, cạnh tranh confirm/expire/release và kiểm thử bất biến `availableQuantity >= 0`.
- Payment và luồng Order: unique payment theo order, closure fence, đối soát UNKNOWN, refund toàn phần và callback đến muộn; chỉ mô phỏng, không tích hợp thanh toán thật.
- Tiến độ và phục hồi: triển khai đúng bộ mặc định và xác thực demo đã chốt; hoàn thiện công cụ can thiệp MANUAL_REVIEW có audit và chứng minh restart không đặt lại deadline hoặc tạo action mới.
- Bộ contract/10 trạng thái được giữ nguyên; không được bỏ cơ chế idempotency/fence chỉ vì chạy một instance. Ma trận race condition và các quyết định triển khai còn mở nằm trong implementation-roadmap.
