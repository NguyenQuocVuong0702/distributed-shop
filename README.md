# Distributed Shop

Distributed Shop là dự án cá nhân do **một người phát triển với sự hỗ trợ của Codex**, phục vụ học Backend Java, hệ phân tán và xây dựng portfolio. Hệ thống bán hàng theo kiến trúc microservices hướng tới khả năng mở rộng và chịu lỗi, tập trung vào Saga, cạnh tranh tồn kho, thanh toán idempotent và phục hồi khi dịch vụ gặp sự cố.

**Trạng thái hiện tại:** đã có MySQL và cả bốn service Product, Inventory, Order, Payment baseline REST với migration, xác thực demo và điều phối lưu bền. Payment chỉ mô phỏng; có ledger chống trùng, callback/retry, closure/refund và phục hồi. Đã kiểm thử bốn service thật; gate nhận đơn chỉ mở sau khi Payment healthy và kiểm chứng tích hợp đạt. Gateway, Frontend, RabbitMQ/Redis/Monitoring chưa được triển khai; các lời gọi demo hiện qua loopback trực tiếp.

## Công nghệ dự kiến

| Nhóm | Công nghệ |
| --- | --- |
| Backend | Java 21, Spring Boot 4.1.3, REST API; Spring Cloud Gateway ở bước sau |
| Build | Maven Wrapper 3.3.4, Maven 3.9.16 |
| Dữ liệu và messaging | MySQL, RabbitMQ, Redis |
| Hạ tầng | Docker Compose, Git |
| Kiểm thử và quan sát | JMeter, Prometheus, Grafana |
| Frontend | HTML, CSS và JavaScript thuần, chưa dùng framework |

Đã xác minh Java 21 với Spring Boot 4.1.3 và train Spring Cloud 2025.1.2 dự kiến cho Gateway; Product chưa thêm dependency Cloud. Quyết định và nguồn kiểm chứng tại [java-platform.md](docs/architecture/java-platform.md). MySQL giữ image `mysql:8.4.13.1` trong dòng 8.4 LTS.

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

MySQL bind `127.0.0.1:${MYSQL_PORT:-3306}`, Product bind `127.0.0.1:${PRODUCT_PORT:-8082}` cho debug; các thành phần khác mới là quy ước port. Container giao tiếp qua tên dịch vụ và port nội bộ. Khi tăng số replica, mỗi container có thể dùng cùng port nội bộ; không ánh xạ tất cả replica vào cùng một host port.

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

Bộ phiên bản dùng chung đã được ghi lại, Product đã dùng Maven Wrapper và Flyway. Các service tiếp theo triển khai tuần tự theo roadmap, không coi việc Product chạy được là đã hoàn thành các phụ thuộc đặt hàng.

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

Chạy kiểm tra đăng nhập, quyền chéo và persistence bằng `infrastructure/mysql/Verify-MySql.ps1 -Restart`. Hướng dẫn cấu hình, kết nối, init lần đầu và reset tại [infrastructure/mysql/README.md](infrastructure/mysql/README.md). Script MySQL chỉ dọn bảng probe của nó, không reset Product đã migrate.

## Chạy và kiểm thử Product Service

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\product-service\Initialize-DemoConfig.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\product-service\Test-Product.ps1
docker compose --project-name distributed-shop build product-service
docker compose --project-name distributed-shop up -d --wait --wait-timeout 180 product-service
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\product-service\Smoke-Product.ps1 -Restart
```

Unit/Integration Test dùng MySQL tmpfs riêng, không reset bộ seed demo hoặc xóa volume hiện có. Flyway V1/V2 tạo schema và năm sản phẩm chỉ trong product_db bằng product_user; không có dữ liệu tồn kho. `.env` chỉ được bổ sung key thiếu, không ghi đè password; token/digest không in ra báo cáo. Container Product chỉ nhận digest, dùng runtime non-root, readiness Actuator và giới hạn mặc định 512 MiB RAM.

Hướng dẫn source/config/API, kiểm thử và các giới hạn tại [product-service/README.md](product-service/README.md). Gateway chưa có nên API chỉ được gọi trực tiếp qua loopback cho demo/test; API nội bộ vẫn yêu cầu service:order và không được mặc định công khai khi thêm Gateway.

Inventory dùng cùng nền tảng Product, database `inventory_db/inventory_user`, port debug loopback 8083. Chạy helper `inventory-service/Initialize-DemoConfig.ps1`, kiểm thử bằng `inventory-service/Test-Inventory.ps1`, rồi `docker compose -p distributed-shop up -d --build --wait inventory-service`. Hướng dẫn API, bảo vệ tồn kho và smoke test không thay seed tại [inventory-service/README.md](inventory-service/README.md).

Order dùng `order_db/order_user`, port loopback 8081; Payment dùng `payment_db/payment_user`, port loopback 8084. Cấu hình mẫu vẫn giữ `ORDER_ACCEPT_NEW_ORDERS=false`; chỉ bật sau khi Payment healthy và test tích hợp đạt. Chạy `payment-service/Initialize-DemoConfig.ps1`, `payment-service/Test-Payment.ps1`, build/start Payment rồi Order; nghiệm thu bằng `payment-service/Verify-Baseline.ps1 -RestartPayment`. Test dùng SKU riêng, không đổi seed hoặc xóa volume. Hướng dẫn tại [Order README](order-service/README.md) và [Payment README](payment-service/README.md). Test-Order.ps1 vẫn là regression cục bộ có double; Test-Payment.ps1/Verify-Baseline.ps1 cung cấp bằng chứng bốn service thật.

## Kiểm thử và bảo mật

- Unit Test và Integration Test được bổ sung sau từng chức năng; bước 12 chạy regression toàn hệ thống, hoàn thiện CI/CD, hướng dẫn demo, bằng chứng đo và báo cáo quyết định kỹ thuật cho portfolio. Không công bố kết quả kiểm thử/hiệu năng chưa chạy.
- `tests/scalability/`: kịch bản JMeter, tải thử và so sánh throughput/latency khi tăng instance.
- `tests/concurrency/`: đặt hàng đồng thời, không bán vượt tồn kho và chống xử lý thanh toán trùng.
- `tests/fault-tolerance/`: mô phỏng gián đoạn, timeout, message lặp và phục hồi Saga.
- `monitoring/`: vị trí dự kiến cho cấu hình Prometheus, Grafana và dashboard.
- Không commit `.env`, mật khẩu, token, private key hoặc log có dữ liệu nhạy cảm. Chỉ dùng `.env.example`/`.env.sample` với placeholder nếu cần.
- `.gitignore` đã loại trừ build output, file IDE cá nhân, dữ liệu runtime cục bộ và các file môi trường chứa bí mật. Luôn kiểm tra diff trước khi stage/commit; ignore không tự bỏ theo dõi file đã được Git quản lý.

Việc khởi tạo lần này không bao gồm commit hoặc push Git.
