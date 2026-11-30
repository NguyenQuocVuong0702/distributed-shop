# Distributed Shop

Đồ án môn **Các hệ thống phân tán**: hệ thống bán hàng theo kiến trúc microservices, hướng tới khả năng mở rộng và chịu lỗi. Các tình huống trọng tâm gồm đặt hàng qua Saga, kiểm soát cạnh tranh tồn kho, thanh toán idempotent và phục hồi khi dịch vụ gặp sự cố.

**Trạng thái hiện tại:** chỉ khởi tạo Git, cấu trúc monorepo và tài liệu. Chưa có Spring Boot application, logic nghiệp vụ, Maven Wrapper, Docker Compose hay môi trường chạy được. Các công nghệ và cơ chế dưới đây là kế hoạch triển khai.

## Công nghệ dự kiến

| Nhóm | Công nghệ |
| --- | --- |
| Backend | Java 21, Spring Boot, Spring Cloud Gateway, REST API |
| Build | Maven Wrapper, phiên bản/BOM sẽ chốt khi khởi tạo ứng dụng |
| Dữ liệu và messaging | MySQL, RabbitMQ, Redis |
| Hạ tầng | Docker Compose, Git |
| Kiểm thử và quan sát | JMeter, Prometheus, Grafana |
| Frontend | Chưa chọn framework |

Phiên bản Spring Boot và Spring Cloud sẽ được kiểm tra tương thích Java 21 và chọn bản ổn định ở nhiệm vụ khởi tạo ứng dụng. Repository hiện chưa cố định phiên bản framework hoặc image.

## Cấu trúc monorepo

```text
CuoiKi/
├── AGENTS.md
├── README.md
├── .gitignore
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
│   │   └── system-architecture.md
│   ├── api-contracts/
│   ├── database/
│   └── diagrams/
└── distributed-shop/  (thư mục rỗng đã có trước, được giữ nguyên)
```

Gốc monorepo là thư mục workspace `CuoiKi`, không phải `distributed-shop/`. Thư mục rỗng có sẵn này chưa được sử dụng. Các thư mục chức năng chưa có nội dung được giữ trong Git bằng `.gitkeep`; có thể bỏ file giữ chỗ khi bổ sung nội dung thật trong nhiệm vụ tiếp theo.

## Phân công

| Thành viên | Phạm vi chính |
| --- | --- |
| TV1 | Order Service, API Gateway, kiến trúc, RabbitMQ, Saga, Load Balancing |
| TV2 | Product Service, Inventory Service, Concurrency Control, Redis, Replication |
| TV3 | Payment Service, Idempotency, Docker Compose, Monitoring, Fault Tolerance |

Frontend sẽ được nhóm thống nhất người phụ trách. Thay đổi module của người khác cần được đồng ý trước; quy tắc chi tiết nằm trong [AGENTS.md](AGENTS.md).

## Kiến trúc và port

Client truy cập Gateway; Gateway định tuyến REST tới dịch vụ nghiệp vụ. Order điều phối Saga qua RabbitMQ với Inventory và Payment. Mỗi dịch vụ nghiệp vụ sở hữu database riêng; giai đoạn đầu có thể đặt các database trên cùng một MySQL instance. Redis dự kiến dùng làm cache sản phẩm, MySQL là nguồn dữ liệu chuẩn.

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

Đây là quy ước port, chưa có tiến trình hoặc container nào được cấu hình. Container giao tiếp qua tên dịch vụ và port nội bộ. Khi tăng số replica, mỗi container có thể dùng cùng port nội bộ; không ánh xạ tất cả replica vào cùng một host port.

Thiết kế giai đoạn đầu, kiến trúc mục tiêu, luồng Saga và các giới hạn chịu lỗi được mô tả tại [system-architecture.md](docs/architecture/system-architecture.md).

## Hướng triển khai

1. Thống nhất API/event contract, mô hình dữ liệu, trạng thái đơn hàng và quy tắc bù trừ trong `docs/`.
2. Chọn bộ phiên bản ổn định tương thích Java 21; khởi tạo các ứng dụng và Maven Wrapper. Chốt cách tổ chức Maven trước khi thêm lệnh build chung.
3. Xây dựng cấu hình môi trường, migration và Docker Compose; chỉ dùng placeholder trong file mẫu, truyền bí mật qua môi trường/secrets. Bổ sung `.dockerignore` khi tạo Dockerfile.
4. Triển khai REST cho sản phẩm, tồn kho, đơn hàng và thanh toán; bổ sung transaction cục bộ, kiểm soát cạnh tranh và idempotency.
5. Triển khai Saga, lưu trạng thái bền vững, outbox/inbox khi cần, retry có giới hạn, DLQ và xử lý bù.
6. Thêm metrics/log có correlation ID, Prometheus, Grafana; kiểm thử tính đúng đắn, tải và lỗi.
7. Đo baseline một instance, sau đó thử nhiều instance, load balancing và replication. Chỉ công bố kết quả mở rộng/chịu lỗi có bằng chứng đo.

Chưa có lệnh chạy ứng dụng hoặc Docker ở giai đoạn này. Không cần tải dependency để sử dụng bộ tài liệu và cấu trúc hiện tại.

## Kiểm thử và bảo mật

- `tests/scalability/`: kịch bản JMeter, tải thử và so sánh throughput/latency khi tăng instance.
- `tests/concurrency/`: đặt hàng đồng thời, không bán vượt tồn kho và chống xử lý thanh toán trùng.
- `tests/fault-tolerance/`: mô phỏng gián đoạn, timeout, message lặp và phục hồi Saga.
- `monitoring/`: vị trí dự kiến cho cấu hình Prometheus, Grafana và dashboard.
- Không commit `.env`, mật khẩu, token, private key hoặc log có dữ liệu nhạy cảm. Chỉ dùng `.env.example`/`.env.sample` với placeholder nếu cần.
- `.gitignore` đã loại trừ build output, file IDE cá nhân, dữ liệu runtime cục bộ và các file môi trường chứa bí mật. Luôn kiểm tra diff trước khi stage/commit; ignore không tự bỏ theo dõi file đã được Git quản lý.

Việc khởi tạo lần này không bao gồm commit hoặc push Git.
