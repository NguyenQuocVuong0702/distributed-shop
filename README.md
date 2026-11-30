# Distributed Shop

Distributed Shop là dự án cá nhân do **một người phát triển với sự hỗ trợ của Codex**, phục vụ học Backend Java, hệ phân tán và xây dựng portfolio. Hệ thống bán hàng theo kiến trúc microservices hướng tới khả năng mở rộng và chịu lỗi, tập trung vào Saga, cạnh tranh tồn kho, thanh toán idempotent và phục hồi khi dịch vụ gặp sự cố.

**Trạng thái hiện tại:** đã có cấu trúc, thiết kế và hạ tầng Docker Compose chỉ cho MySQL, bốn database/user tách biệt. Chưa có bảng nghiệp vụ, seed sản phẩm, Spring Boot application, logic nghiệp vụ hoặc Maven Wrapper; RabbitMQ/Redis/Monitoring vẫn là kế hoạch.

## Công nghệ dự kiến

| Nhóm | Công nghệ |
| --- | --- |
| Backend | Java 21, Spring Boot, Spring Cloud Gateway, REST API |
| Build | Maven Wrapper, phiên bản/BOM sẽ chốt khi khởi tạo ứng dụng |
| Dữ liệu và messaging | MySQL, RabbitMQ, Redis |
| Hạ tầng | Docker Compose, Git |
| Kiểm thử và quan sát | JMeter, Prometheus, Grafana |
| Frontend | HTML, CSS và JavaScript thuần, chưa dùng framework |

Phiên bản Spring Boot và Spring Cloud sẽ được kiểm tra tương thích Java 21 và chọn bản ổn định ở nhiệm vụ khởi tạo ứng dụng. Framework chưa được chốt; riêng MySQL đã pin Docker Official Image `mysql:8.4.13.1` trong dòng 8.4 LTS.

## Cấu trúc monorepo

```text
CuoiKi/
├── AGENTS.md
├── README.md
├── .gitignore
├── .env.example
├── docker-compose.yml
├── api-gateway/
├── order-service/
├── product-service/
├── inventory-service/
├── payment-service/
├── frontend/
├── infrastructure/
├── monitoring/
├── tests/
│   ├── scalability/
│   ├── concurrency/
│   └── fault-tolerance/
├── docs/
│   ├── architecture/
│   │   ├── system-architecture.md
│   │   ├── order-lifecycle.md
│   │   └── implementation-roadmap.md
│   ├── api-contracts/  (quy ước chung và contract 4 dịch vụ)
│   ├── database/
│   │   └── seed-data.md
│   └── diagrams/
│       └── order-flow.md
└── distributed-shop/  (thư mục rỗng đã có trước, được giữ nguyên)
```

Gốc monorepo là thư mục workspace `CuoiKi`, không phải `distributed-shop/`. Thư mục rỗng có sẵn này chưa được sử dụng. Các thư mục chức năng chưa có nội dung được giữ trong Git bằng `.gitkeep`; có thể bỏ file giữ chỗ khi bổ sung nội dung thật trong nhiệm vụ tiếp theo.

## Cách phát triển

Một người quản lý toàn bộ code, hạ tầng, kiểm thử và tài liệu; Codex hỗ trợ theo từng nhiệm vụ. Không chia quyền chỉnh sửa theo thành viên. Monorepo giữ bốn microservices nghiệp vụ Product, Inventory, Order, Payment và một API Gateway riêng; mỗi dịch vụ vẫn sở hữu dữ liệu của mình.

Phát triển tuần tự, kiểm thử sau từng chức năng và ghi lại quyết định kỹ thuật để phục vụ portfolio. Không ấn định số tuần thực hiện; không triển khai nhiều công nghệ cùng lúc. Quy tắc làm việc nằm trong [AGENTS.md](AGENTS.md).

## Kiến trúc và port

Baseline ở bước 3..7 dùng REST và tiến độ điều phối lưu bền trong Order. Gateway chỉ công khai API Order/Product theo allowlist; Inventory, Payment và mọi `/internal/v1/**` được bảo vệ và gọi trực tiếp giữa dịch vụ. Bước 8 bổ sung RabbitMQ/Saga với Outbox/Inbox tối thiểu; bước 9 hoàn thiện kiểm thử phục hồi, bước 10 đo scaling/monitoring và bước 11 mở rộng các tính năng nâng cao. Mỗi dịch vụ nghiệp vụ sở hữu database riêng; baseline có thể đặt bốn database trên cùng một MySQL instance. Redis là cache sản phẩm ở phần nâng cao, MySQL là nguồn dữ liệu chuẩn.

Idempotency, transaction cục bộ, đối soát, tombstone chặn yêu cầu đến muộn và giao dịch bù phải giữ xuyên suốt lộ trình. Timeout không có nghĩa là thanh toán thất bại; đơn chỉ kết thúc khi có bằng chứng về cả tiền và tồn kho. Chỉ dùng thanh toán mô phỏng.

| Thành phần | Port dự kiến trong môi trường phát triển |
| --- | --- |
| API Gateway | 8080 |
| Order Service | 8081 |
| Product Service | 8082 |
| Inventory Service | 8083 |
| Payment Service | 8084 |
| Frontend | 3000 |
| MySQL | 3306 |
| RabbitMQ AMQP / Management UI | 5672 / 15672 |
| Redis | 6379 |
| Prometheus | 9090 |
| Grafana | 3001 (host), dự kiến ánh xạ tới 3000 trong container |

MySQL đã được cấu hình bind `127.0.0.1:${MYSQL_PORT:-3306}`; các thành phần còn lại mới là quy ước port. Container giao tiếp qua tên dịch vụ và port nội bộ. Khi tăng số replica, mỗi container có thể dùng cùng port nội bộ; không ánh xạ tất cả replica vào cùng một host port.

Thiết kế giai đoạn đầu, kiến trúc mục tiêu, luồng Saga và các giới hạn chịu lỗi được mô tả tại [system-architecture.md](docs/architecture/system-architecture.md).

## Hướng triển khai

| Bước tuần tự | Phạm vi |
| --- | --- |
| 1 | Hoàn thiện thiết kế |
| 2 | Docker Compose, MySQL và dữ liệu mẫu |
| 3 | Product Service |
| 4 | Inventory Service |
| 5 | Order Service |
| 6 | Payment Service |
| 7 | API Gateway và Frontend HTML/CSS/JavaScript thuần |
| 8 | RabbitMQ và Saga |
| 9 | Fault Tolerance và Recovery |
| 10 | Load Balancing, Scaling và Monitoring |
| 11 | Tính năng nâng cao: Outbox, Redis, Replication, Distributed Tracing, Auto Scaling |
| 12 | Kiểm thử và báo cáo; hoàn thiện CI/CD và portfolio |

Chi tiết phụ thuộc và tiêu chí đạt tại [implementation-roadmap.md](docs/architecture/implementation-roadmap.md). Order ở bước 5 kiểm thử bằng test double đúng contract trước khi tích hợp Payment thật ở bước 6; chỉ có demo đầy đủ qua Gateway ở bước 7. Outbox/Inbox tối thiểu cần có khi bật luồng RabbitMQ ở bước 8 để giữ bảo đảm lưu bền; bước 11 hoàn thiện và tối ưu. Không dùng một bước đã đạt để tuyên bố toàn bộ contract hoàn thành. Feature chưa hỗ trợ phải ghi rõ và không nhận rồi xử lý sai.

Bộ phiên bản ứng dụng tương thích Java 21 và Maven Wrapper/migration sẽ được chốt ở bước khởi tạo ứng dụng. Nhiệm vụ hạ tầng hiện tại chỉ pin/pull MySQL, chưa tải dependency Maven hoặc khởi tạo Spring Boot.

## Cấu hình demo và dữ liệu mẫu

Mặc định dùng chung: reservation TTL **300 giây**, connect timeout **1 giây**, request timeout **3 giây**, retry backoff **1/2/4 giây**, reconciliation interval **5 giây**, manual review threshold **15 phút**. Tất cả cấu hình được; tên biến và semantics tại [common-conventions.md](docs/api-contracts/common-conventions.md).

Demo dùng opaque bearer token ngoài repository, ánh xạ principal phía server; token nội bộ riêng từng cặp dịch vụ và có quyền theo endpoint. Không có Auth Service riêng. Không tin danh tính từ body/header tùy ý, không nhúng token vào JavaScript; frontend nhập token demo và giữ trong bộ nhớ phiên trang. Cơ chế này chỉ dành localhost/mạng cô lập được kiểm soát, chưa đủ cho production. Chi tiết và giới hạn bảo mật nằm trong quy ước chung.

[seed-data.md](docs/database/seed-data.md) quy định 5 sản phẩm với UUID cố định, cùng productId ở Product/Inventory; một sản phẩm tồn 10 để kiểm thử 100 đơn đồng thời. Reset phải dừng toàn bộ tiến trình cũ và đồng bộ các dữ liệu thử nghiệm liên quan trước khi chạy lại.

## Chạy hạ tầng MySQL

Từ gốc workspace, với Docker Engine/Linux containers đang chạy:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\infrastructure\mysql\Initialize-LocalEnv.ps1
docker compose --project-name distributed-shop config --quiet
docker compose --project-name distributed-shop up -d --wait --wait-timeout 180 mysql
docker compose --project-name distributed-shop ps
```

Script chỉ tạo `.env` nếu chưa có, sinh credential ngẫu nhiên và không in giá trị. `.env` phải được Git bỏ qua; không commit hoặc dán nội dung file vào báo cáo. Nếu port 3306 bận, đổi MYSQL_PORT trong `.env`, không dừng container khác. Named volume giữ dữ liệu qua stop/restart; không xóa volume khi chưa xác nhận mất dữ liệu.

Chạy kiểm tra đăng nhập, quyền chéo và persistence bằng `infrastructure/mysql/Verify-MySql.ps1 -Restart`. Hướng dẫn đầy đủ về cấu hình, kết nối, init lần đầu, kiểm thử và reset tại [infrastructure/mysql/README.md](infrastructure/mysql/README.md). Chưa có lệnh chạy ứng dụng Spring Boot hoặc seed nghiệp vụ.

## Kiểm thử và bảo mật

- Unit Test và Integration Test được bổ sung sau từng chức năng; bước 12 chạy regression toàn hệ thống, hoàn thiện CI/CD, hướng dẫn demo, bằng chứng đo và báo cáo quyết định kỹ thuật cho portfolio. Không công bố kết quả kiểm thử/hiệu năng chưa chạy.
- `tests/scalability/`: kịch bản JMeter, tải thử và so sánh throughput/latency khi tăng instance.
- `tests/concurrency/`: đặt hàng đồng thời, không bán vượt tồn kho và chống xử lý thanh toán trùng.
- `tests/fault-tolerance/`: mô phỏng gián đoạn, timeout, message lặp và phục hồi Saga.
- `monitoring/`: vị trí dự kiến cho cấu hình Prometheus, Grafana và dashboard.
- Không commit `.env`, mật khẩu, token, private key hoặc log có dữ liệu nhạy cảm. Chỉ dùng `.env.example`/`.env.sample` với placeholder nếu cần.
- `.gitignore` đã loại trừ build output, file IDE cá nhân, dữ liệu runtime cục bộ và các file môi trường chứa bí mật. Luôn kiểm tra diff trước khi stage/commit; ignore không tự bỏ theo dõi file đã được Git quản lý.

Việc khởi tạo lần này không bao gồm commit hoặc push Git.
