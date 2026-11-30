# Quy tắc phát triển Distributed Shop

## Phạm vi và trạng thái

- Monorepo cho đồ án môn Các hệ thống phân tán, sử dụng Java 21 và Maven Wrapper.
- Hiện tại chỉ có cấu trúc thư mục và tài liệu; chưa có Spring Boot application, logic nghiệp vụ, dependency hay môi trường container chạy được.
- Tài liệu viết bằng tiếng Việt; code, tên kỹ thuật, API, biến và tên file dùng tiếng Anh.
- Đọc `README.md`, tài liệu trong `docs/architecture/` và trạng thái Git trước khi thay đổi. Nếu có `AGENTS.md` trong module thì đọc thêm quy tắc của module đó.
- Không xóa hoặc ghi đè file có sẵn khi chưa được xác nhận. Không tự commit, push hoặc chạy thao tác Git phá hủy lịch sử nếu chưa được yêu cầu.

## Phân công và quyền thay đổi

| Thành viên | Module chính | Trách nhiệm liên quan |
| --- | --- | --- |
| TV1 | `order-service/`, `api-gateway/` | Kiến trúc, RabbitMQ, Saga, Load Balancing |
| TV2 | `product-service/`, `inventory-service/` | Concurrency Control, Redis, Replication |
| TV3 | `payment-service/` | Idempotency, Docker Compose, Monitoring, Fault Tolerance |

- Không tự ý sửa module của thành viên khác. Trước khi thay đổi phải có sự đồng ý của người phụ trách hoặc yêu cầu rõ ràng của người dùng/người quản lý đồ án; mô tả phạm vi trong PR.
- Tài nguyên dùng chung cần phối hợp: TV1 điều phối `docs/architecture/`, `docs/api-contracts/`, `docs/diagrams/` và thiết kế RabbitMQ; TV2 điều phối `docs/database/`; TV3 điều phối `infrastructure/`, `monitoring/` và môi trường kiểm thử.
- Chủ sở hữu nghiệp vụ vẫn chịu trách nhiệm cập nhật contract và thiết kế dữ liệu của dịch vụ mình. Thay đổi contract dùng chung phải được các bên tích hợp rà soát.
- `tests/scalability/` do TV1 điều phối, `tests/concurrency/` do TV2 điều phối, `tests/fault-tolerance/` do TV3 điều phối; cả nhóm tham gia xác minh.
- `frontend/` chưa phân công riêng; thống nhất người phụ trách trước khi triển khai.

## Kiến trúc và contract

- Bám theo `docs/architecture/system-architecture.md`; luôn phân biệt trạng thái hiện tại, thiết kế giai đoạn đầu và kiến trúc mục tiêu.
- Client gọi các dịch vụ qua API Gateway. Gateway xử lý định tuyến và các chính sách biên; nghiệp vụ thuộc từng dịch vụ.
- Mỗi dịch vụ nghiệp vụ sở hữu dữ liệu riêng. Giai đoạn đầu có thể dùng chung một MySQL instance nhưng tách database/schema và tài khoản theo dịch vụ. Không truy vấn trực tiếp hoặc tạo khóa ngoại xuyên database của dịch vụ khác.
- REST dùng cho yêu cầu cần phản hồi trực tiếp. RabbitMQ dùng cho luồng nghiệp vụ bất đồng bộ giữa Order, Inventory và Payment. Product và Inventory trao đổi qua contract khi cần, không dùng chung bảng.
- Order Service điều phối Saga đặt hàng. Không dùng một transaction cơ sở dữ liệu bao trùm nhiều dịch vụ.
- Giả định message có thể được giao lại. Thiết kế idempotency, trạng thái Saga lưu bền, retry có giới hạn, DLQ và xử lý bù; không tuyên bố exactly-once.
- Cập nhật `docs/api-contracts/` trước hoặc cùng lúc với thay đổi API/event: method/path, status code, payload, validation, error format, version và quy tắc idempotency.
- Event cần có `eventId`, `eventType`, `schemaVersion`, `occurredAt`, `correlationId` và định danh nghiệp vụ phù hợp. Không đưa bí mật hoặc dữ liệu thanh toán nhạy cảm vào message.

## Quy tắc triển khai

- Khi được giao khởi tạo ứng dụng, chọn và xác minh các phiên bản Spring Boot, Spring Cloud và thư viện ổn định, tương thích Java 21 từ tài liệu chính thức; ghi lại phiên bản/BOM. Không mặc định lấy bản mới nhất.
- Dùng Maven Wrapper để thống nhất build; không commit `target/`, dependency cache hoặc file cấu hình IDE cá nhân.
- Tách API/controller, nghiệp vụ và truy cập dữ liệu theo nhu cầu thực tế. Validate đầu vào, trả lỗi nhất quán và tránh đưa stack trace ra client.
- Dùng transaction cục bộ cho thay đổi nguyên tử; ràng buộc unique, khóa hoặc optimistic locking phải phù hợp với tình huống cạnh tranh thực tế.
- Dùng correlation ID xuyên REST/message/log. Khi thêm metrics, tránh label có cardinality cao như `orderId` hoặc `userId`.
- Thay đổi nhỏ, đúng phạm vi; không refactor module không liên quan. Nhánh tính năng theo dạng `feature/<module>-<topic>`, sửa lỗi theo `fix/<module>-<topic>`.
- PR mô tả hành vi thay đổi, module bị tác động, contract/migration liên quan và bằng chứng kiểm thử. Không đưa thay đổi ngoài phân công vào PR mà chưa phối hợp.

## Bảo mật cấu hình

- Không commit mật khẩu thật, token, private key, thông tin truy cập cloud hoặc dữ liệu cá nhân. Không ghi bí mật vào log hay tài liệu.
- Cấu hình nhạy cảm được truyền qua biến môi trường hoặc cơ chế secrets. `.env` và các biến thể chứa bí mật phải được Git bỏ qua.
- Chỉ tạo `.env.example`/`.env.sample` với tên biến và placeholder không dùng được để đăng nhập. Tương tự với `application-*.example.yml` nếu cần minh họa.
- Không hard-code credential trong `application.yml`, Docker Compose hoặc dashboard. Tài khoản database áp dụng quyền tối thiểu theo dịch vụ.
- Docker image/build context không được chứa `.env` hoặc secrets; khi tạo Dockerfile phải bổ sung `.dockerignore` phù hợp. `.gitignore` không thay thế `.dockerignore`.
- Mặc định chỉ công khai Gateway và giao diện cần demo. Port database, broker, cache và trang quản trị chỉ mở cho môi trường phát triển tin cậy khi cần.
- Nếu phát hiện lộ bí mật, dừng phát tán, thông báo chủ sở hữu và thu hồi/đổi credential; chỉ xóa file khỏi commit mới không đủ xử lý lịch sử đã lộ.

## Kiểm thử và phối hợp

- Khi có ứng dụng: chạy build và kiểm thử bằng Maven Wrapper phù hợp với cấu trúc Maven đã chọn; ghi rõ lệnh và kết quả. Không báo kiểm thử đạt nếu chưa chạy.
- Unit test tập trung quy tắc nghiệp vụ; integration test xác minh MySQL, RabbitMQ, Redis và migration; contract test xác minh tương thích API/event.
- `tests/scalability/`: JMeter và kết quả so sánh tải giữa một và nhiều instance; đo throughput, latency p95/p99, error rate và cấu hình tài nguyên.
- `tests/concurrency/`: tranh chấp tồn kho, không bán vượt số lượng, retry đồng thời và thanh toán lặp; xác minh bất biến dữ liệu.
- `tests/fault-tolerance/`: dừng dịch vụ/broker, timeout, message trùng hoặc đến muộn, restart và phục hồi Saga; xác minh trạng thái cuối và bù trừ.
- Mỗi kịch bản cần dữ liệu, điều kiện đầu, cách chạy, tiêu chí đạt và cách dọn dữ liệu. Không load test trên hệ thống ngoài phạm vi được cho phép.
- Chỉ khởi động container hoặc tải dependency khi nhiệm vụ cho phép. Giai đoạn dựng cấu trúc hiện tại chỉ kiểm tra file, thư mục, tài liệu và Git.
- Trước bàn giao, kiểm tra `git diff`, `git status`, danh sách file và nguy cơ lộ bí mật; báo rõ phần chưa chạy và vấn đề còn tồn tại.
