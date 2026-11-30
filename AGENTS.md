# Quy tắc phát triển Distributed Shop

## Phạm vi và trạng thái

- Distributed Shop là dự án cá nhân do một người phát triển với sự hỗ trợ của Codex, phục vụ học Backend Java, hệ phân tán và xây dựng portfolio. Sử dụng Java 21, Maven Wrapper và kiến trúc Monorepo.
- Hiện tại chỉ có cấu trúc thư mục và tài liệu; chưa có Spring Boot application, logic nghiệp vụ, dependency hay môi trường container chạy được.
- Tài liệu viết bằng tiếng Việt; code, tên kỹ thuật, API, biến và tên file dùng tiếng Anh.
- Đọc `README.md`, tài liệu trong `docs/architecture/` và trạng thái Git trước khi thay đổi. Nếu có `AGENTS.md` trong module thì đọc thêm quy tắc của module đó.
- Không xóa hoặc ghi đè file có sẵn khi chưa được xác nhận. Không tự commit, push hoặc chạy thao tác Git phá hủy lịch sử nếu chưa được yêu cầu.

## Phạm vi chỉnh sửa và cách làm việc

- Một người chịu trách nhiệm toàn bộ repository; Codex hỗ trợ phân tích, triển khai, kiểm thử và review theo nhiệm vụ được giao. Không có giới hạn chỉnh sửa module theo thành viên.
- Có thể cập nhật mọi module và tài liệu liên quan trong phạm vi nhiệm vụ đã được cho phép; giữ thay đổi nhỏ, bảo toàn công việc có sẵn và báo tác động xuyên module. Không tự mở rộng phạm vi sang tính năng khác.
- Ranh giới sở hữu dữ liệu vẫn thuộc từng dịch vụ, không phụ thuộc số người phát triển: bốn microservices nghiệp vụ là Product, Inventory, Order và Payment; API Gateway là thành phần biên.
- Khi thay đổi contract, tự rà soát tất cả caller/consumer, schema, dữ liệu và kiểm thử liên quan; không sửa nghiệp vụ hoặc API nếu không có lý do kỹ thuật rõ ràng và phạm vi cho phép.
- Phát triển tuần tự, một chức năng hoặc một phụ thuộc chính mỗi lần; kiểm thử sau mỗi chức năng. Không đưa nhiều công nghệ mới vào cùng một thay đổi.
- `frontend/` ban đầu dùng HTML, CSS và JavaScript thuần. `infrastructure/`, `monitoring/`, `tests/` và `docs/` cùng nằm trong trách nhiệm của người phát triển.

## Kiến trúc và contract

- Bám theo `docs/architecture/system-architecture.md`; luôn phân biệt trạng thái hiện tại, thiết kế giai đoạn đầu và kiến trúc mục tiêu.
- Client gọi các dịch vụ qua API Gateway. Gateway xử lý định tuyến và các chính sách biên; nghiệp vụ thuộc từng dịch vụ.
- Mỗi dịch vụ nghiệp vụ sở hữu dữ liệu riêng. Giai đoạn đầu có thể dùng chung một MySQL instance nhưng tách database/schema và tài khoản theo dịch vụ. Không truy vấn trực tiếp hoặc tạo khóa ngoại xuyên database của dịch vụ khác.
- Baseline REST được xây dựng tuần tự ở bước 3..7 của roadmap, với tiến độ điều phối lưu bền trong Order. Lưu ý định, request/key, kết quả và công việc tiếp theo bằng transaction cục bộ; không giữ khóa database khi chờ HTTP. Callback REST có inbox chống trùng ngay ở baseline.
- Bước 8 nâng cấp RabbitMQ và Saga Orchestration; Order vẫn điều phối. Outbox/Inbox tối thiểu là phụ thuộc bắt buộc khi bật xử lý message nghiệp vụ, không lùi bảo đảm nguyên tử tới bước 11. Bước 11 hoàn thiện/tối ưu Outbox và các tính năng nâng cao. Outbox cùng transaction nghiệp vụ, inbox cùng transaction xử lý message; không chạy hai transport để thực thi trùng một action.
- Không dùng một transaction cơ sở dữ liệu bao trùm nhiều dịch vụ. Giữ nguyên tombstone release/closure, đối soát, giao dịch bù và chống yêu cầu đến muộn khi đổi transport.
- Giả định message có thể được giao lại. Thiết kế idempotency, trạng thái Saga lưu bền, retry có giới hạn, DLQ và xử lý bù; không tuyên bố exactly-once.
- Cập nhật `docs/api-contracts/` trước hoặc cùng lúc với thay đổi API/event: method/path, status code, payload, validation, error format, version và quy tắc idempotency.
- Event cần có `eventId`, `eventType`, `schemaVersion`, `occurredAt`, `correlationId` và định danh nghiệp vụ phù hợp. Không đưa bí mật hoặc dữ liệu thanh toán nhạy cảm vào message.
- Giữ nguyên 10 trạng thái Order và các điều kiện kết thúc trong `docs/architecture/order-lifecycle.md`; timeout không đồng nghĩa thanh toán thất bại. Không thay một bước còn thiếu bằng cách gán trạng thái cuối giả.

## Lộ trình và cấu hình chung

- Thực hiện 12 bước tuần tự theo `docs/architecture/implementation-roadmap.md`: thiết kế; Docker Compose/MySQL/seed; Product; Inventory; Order; Payment; Gateway/Frontend; RabbitMQ/Saga; Fault Tolerance/Recovery; Load Balancing/Scaling/Monitoring; tính năng nâng cao; kiểm thử/báo cáo và portfolio.
- Không ấn định số tuần thực hiện. Chuyển bước theo phụ thuộc và bằng chứng nghiệm thu, không theo lịch cứng. Unit Test và Integration Test theo từng chức năng; bước hoàn thiện tổng hợp regression, CI/CD và báo cáo.
- Mỗi lần bàn giao nêu rõ phần contract đã triển khai, phần chưa có và kết quả kiểm thử. Hoàn thành một giai đoạn không có nghĩa là hoàn thành toàn bộ contract.
- Mặc định cấu hình được chốt tại `docs/api-contracts/common-conventions.md`: TTL 300 giây; connect timeout 1 giây; request timeout 3 giây; retry backoff 1/2/4 giây; reconciliation interval 5 giây; manual review threshold 900 giây (15 phút). Tất cả phải cấu hình được, không hard-code trong nghiệp vụ.
- Seed dùng UUID cố định theo `docs/database/seed-data.md`. Product và Inventory dùng cùng productId nhưng chỉ seed/reset database do mình sở hữu. Không reset riêng kho khi vẫn còn order/payment/callback có thể chạy.

## Quy tắc triển khai

- Khi được giao khởi tạo ứng dụng, chọn và xác minh các phiên bản Spring Boot, Spring Cloud và thư viện ổn định, tương thích Java 21 từ tài liệu chính thức; ghi lại phiên bản/BOM. Không mặc định lấy bản mới nhất.
- Dùng Maven Wrapper để thống nhất build; không commit `target/`, dependency cache hoặc file cấu hình IDE cá nhân.
- Tách API/controller, nghiệp vụ và truy cập dữ liệu theo nhu cầu thực tế. Validate đầu vào, trả lỗi nhất quán và tránh đưa stack trace ra client.
- Dùng transaction cục bộ cho thay đổi nguyên tử; ràng buộc unique, khóa hoặc optimistic locking phải phù hợp với tình huống cạnh tranh thực tế.
- Dùng correlation ID xuyên REST/message/log. Khi thêm metrics, tránh label có cardinality cao như `orderId` hoặc `userId`.
- Thay đổi nhỏ, đúng phạm vi; không refactor module không liên quan. Nhánh tính năng theo dạng `feature/<module>-<topic>`, sửa lỗi theo `fix/<module>-<topic>`.
- PR hoặc bản bàn giao mô tả hành vi thay đổi, module bị tác động, contract/migration liên quan và bằng chứng kiểm thử. Tự review diff và ghi rõ giới hạn chưa triển khai, không đưa thay đổi không liên quan vào cùng nhiệm vụ.

## Bảo mật cấu hình

- Không commit mật khẩu thật, token, private key, thông tin truy cập cloud hoặc dữ liệu cá nhân. Không ghi bí mật vào log hay tài liệu.
- Cấu hình nhạy cảm được truyền qua biến môi trường hoặc cơ chế secrets. `.env` và các biến thể chứa bí mật phải được Git bỏ qua.
- Chỉ tạo `.env.example`/`.env.sample` với tên biến và placeholder không dùng được để đăng nhập. Tương tự với `application-*.example.yml` nếu cần minh họa.
- Không hard-code credential trong `application.yml`, Docker Compose hoặc dashboard. Tài khoản database áp dụng quyền tối thiểu theo dịch vụ.
- Docker image/build context không được chứa `.env` hoặc secrets; khi tạo Dockerfile phải bổ sung `.dockerignore` phù hợp. `.gitignore` không thay thế `.dockerignore`.
- Mặc định chỉ công khai Gateway và giao diện cần demo. Port database, broker, cache và trang quản trị chỉ mở cho môi trường phát triển tin cậy khi cần.
- Demo dùng opaque bearer token cấu hình ngoài repository, ánh xạ token thành principal phía server theo `docs/api-contracts/common-conventions.md`. Gateway và dịch vụ đích cùng xác minh token người dùng; token nội bộ riêng từng cặp caller/receiver và giới hạn endpoint. Không tin customerId, X-Customer-ID hoặc X-Caller do client tự khai.
- Không tạo Auth Service riêng, không nhúng token vào frontend. Cơ chế demo chỉ phù hợp localhost/mạng cô lập được kiểm soát; không tuyên bố đủ an toàn cho triển khai Internet hoặc production.
- Nếu phát hiện lộ bí mật, dừng phát tán, thông báo chủ sở hữu và thu hồi/đổi credential; chỉ xóa file khỏi commit mới không đủ xử lý lịch sử đã lộ.

## Kiểm thử và bàn giao

- Khi có ứng dụng: chạy build và kiểm thử bằng Maven Wrapper phù hợp với cấu trúc Maven đã chọn; ghi rõ lệnh và kết quả. Không báo kiểm thử đạt nếu chưa chạy.
- Unit test tập trung quy tắc nghiệp vụ; integration test xác minh MySQL, RabbitMQ, Redis và migration; contract test xác minh tương thích API/event.
- Viết/chạy kiểm thử phù hợp sau mỗi chức năng ngay khi có code, không chờ đến bước cuối. Khi dịch vụ phụ thuộc chưa có, dùng test double đúng contract và ghi rõ chưa có bằng chứng tích hợp thật.
- Mục tiêu hoàn thiện gồm Unit Test, Integration Test, regression và CI/CD: build bằng Maven Wrapper, chạy test tự động, lưu báo cáo/artifact, không phát hành khi check bắt buộc thất bại. Nền tảng CI/CD sẽ được chọn riêng; hiện chưa tạo pipeline hoặc triển khai lên môi trường ngoài.
- `tests/scalability/`: JMeter và kết quả so sánh tải giữa một và nhiều instance; đo throughput, latency p95/p99, error rate và cấu hình tài nguyên.
- `tests/concurrency/`: tranh chấp tồn kho, không bán vượt số lượng, retry đồng thời và thanh toán lặp; xác minh bất biến dữ liệu.
- `tests/fault-tolerance/`: dừng dịch vụ/broker, timeout, message trùng hoặc đến muộn, restart và phục hồi Saga; xác minh trạng thái cuối và bù trừ.
- Mỗi kịch bản cần dữ liệu, điều kiện đầu, cách chạy, tiêu chí đạt và cách dọn dữ liệu. Không load test trên hệ thống ngoài phạm vi được cho phép.
- Chỉ khởi động container hoặc tải dependency khi nhiệm vụ cho phép. Giai đoạn dựng cấu trúc hiện tại chỉ kiểm tra file, thư mục, tài liệu và Git.
- Trước bàn giao, kiểm tra `git diff`, `git status`, danh sách file và nguy cơ lộ bí mật; báo rõ phần chưa chạy và vấn đề còn tồn tại.
