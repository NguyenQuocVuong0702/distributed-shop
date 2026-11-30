# Kiến trúc hệ thống Distributed Shop

## 1. Mục tiêu và trạng thái thực tế

Distributed Shop là dự án cá nhân do một người phát triển với sự hỗ trợ của Codex, phục vụ học Backend Java, hệ phân tán và xây dựng portfolio. Monorepo giữ bốn microservices nghiệp vụ Product, Inventory, Order, Payment và API Gateway; trọng tâm là nhất quán cuối cùng, cạnh tranh tồn kho, thanh toán mô phỏng idempotent, mở rộng và phục hồi.

**Hiện tại chỉ có cấu trúc và tài liệu**; chưa có ứng dụng, database, queue, container hoặc kiểm thử nghiệp vụ đang chạy. Sơ đồ là thiết kế, không phải bằng chứng đã triển khai.

- **Baseline — bước 3..7:** một instance mỗi dịch vụ, REST giữa dịch vụ và tiến độ điều phối lưu bền. Order lưu ý định, request/key, kết quả và công việc tiếp theo trong database; callback Payment có inbox chống trùng. Không cần RabbitMQ cho baseline. Nền tảng MySQL/Compose và seed được chuẩn bị trước ở bước 2.
- **Mục tiêu — bước 8..11:** RabbitMQ/Saga ở bước 8 với Outbox/Inbox tối thiểu; bước 9 kiểm chứng phục hồi đầy đủ, bước 10 Load Balancing/Scaling/Monitoring, bước 11 hoàn thiện Outbox và các tính năng nâng cao. Giữ nguyên API công khai, 10 trạng thái Order, tombstone, đối soát và bù.
- Redis cache, Replication, Distributed Tracing và Auto Scaling nằm ở phần nâng cao, triển khai lần lượt sau khi có nhu cầu/bằng chứng. Chưa chọn thêm nền tảng hoặc công cụ cho tracing/auto scaling. Chúng không được thay cơ chế đúng đắn của tồn kho/tiền; không mặc định Docker Compose cung cấp auto scaling hoặc failover nhiều máy.
- Docker Compose trên một máy phục vụ demo; nhiều container cùng máy không chịu được sự cố mất cả máy.

Phạm vi và gate nghiệm thu được quy định trong [implementation-roadmap.md](implementation-roadmap.md). Không tuyên bố toàn bộ contract đã hoàn thành khi chỉ có một vài luồng chạy được.

## 2. Ranh giới trách nhiệm và dữ liệu

| Thành phần | Trách nhiệm | Dữ liệu sở hữu |
| --- | --- | --- |
| Frontend | HTML, CSS và JavaScript thuần; gọi API công khai, không tự chốt giá | Chỉ trạng thái giao diện, không giữ secret trong bundle |
| API Gateway | Xác thực demo, allowlist route công khai, chuyển tiếp REST | Không sở hữu dữ liệu nghiệp vụ |
| Order Service | Vòng đời đơn, tiến độ REST lưu bền; Saga Orchestration ở bước 8 | order_db: snapshot đơn/giá, tiến độ, idempotency, công việc và inbox; outbox tối thiểu khi bật messaging |
| Product Service | Danh mục, giá và snapshot quote server | product_db |
| Inventory Service | Giữ hàng, xuất kho, release/return, TTL và tombstone theo order | inventory_db |
| Payment Service | Một charge mô phỏng/order, đối soát, closure tombstone, refund và thông báo | payment_db |
| Redis | Cache sản phẩm, fallback có kiểm soát | Dữ liệu dẫn xuất, không phải tồn kho chuẩn |
| RabbitMQ | Command/event từ bước 8 | Queue không thay database lưu tiến độ |
| Prometheus / Grafana | Scrape metrics / truy vấn hiển thị metrics | Dữ liệu quan sát |

Mỗi dịch vụ chỉ truy cập database do mình sở hữu. Baseline dùng một MySQL instance chứa bốn database riêng và tài khoản phân quyền riêng, không join/khóa ngoại xuyên dịch vụ. Gateway không truy cập database nghiệp vụ. Product và Inventory dùng cùng productId theo [seed-data.md](../database/seed-data.md), không dùng chung bảng.

Giá và tổng tiền do server xác định, đơn lưu snapshot bất biến; VND là số nguyên, không dùng float/double. Product quote đọc primary; Payment xác minh payment-context qua API Order. Inventory quyết định giữ hàng bằng transaction nguyên tử, không dựa vào cache/availability đã đọc trước.

## 3. Kiến trúc baseline: REST và tiến độ lưu bền

```mermaid
flowchart TB
    User[Người dùng demo] --> FE[Frontend HTML CSS JavaScript :3000]
    FE -->|API công khai và token người dùng| GW[API Gateway :8080]
    GW -->|REST công khai, token được đích xác minh| Order[Order Service :8081]
    GW -->|REST công khai, token được đích xác minh| Product[Product Service :8082]
    Order -->|REST nội bộ, token riêng| Product
    Order -->|REST reservation, release, confirm, return| Inventory[Inventory Service :8083]
    Order -->|REST payment, closure, refund, query| Payment[Payment Service :8084]
    Payment -->|REST payment-context và payment-results| Order
    Worker[Worker phục hồi từ công việc lưu bền] --> Order

    subgraph MYSQL[MySQL instance :3306, bốn database riêng]
        ODB[(order_db)]
        PDB[(product_db)]
        IDB[(inventory_db)]
        PayDB[(payment_db)]
    end
    Order --> ODB
    Product --> PDB
    Inventory --> IDB
    Payment --> PayDB
    Product -.->|Cache tùy giai đoạn| Redis[(Redis :6379)]

    Prom[Prometheus :9090] -.->|Scrape khi đã bật metrics| GW
    Prom -.->|Scrape| Order
    Prom -.->|Scrape| Product
    Prom -.->|Scrape| Inventory
    Prom -.->|Scrape| Payment
    Graf[Grafana host :3001] -->|Truy vấn| Prom
```

Worker là thành phần logic bên trong Order, không phải microservice mới. Tương tự, Inventory có tác vụ expire; Payment có worker mô phỏng/resolver và công việc callback lưu bền. Không giữ transaction/khóa database mở khi chờ HTTP.

Gateway **chỉ** có các route công khai Order/Product trong [common-conventions.md](../api-contracts/common-conventions.md). Không có cạnh Gateway -> Inventory/Payment hoặc proxy wildcard tới internal API. Dịch vụ xác minh token và quyền theo endpoint; mạng nội bộ không thay xác thực.

Port giữ nguyên: Gateway 8080, Order 8081, Product 8082, Inventory 8083, Payment 8084, Frontend 3000, MySQL 3306, RabbitMQ 5672/15672 từ bước 8, Redis 6379, Prometheus 9090, Grafana host 3001/container 3000. Port dịch vụ/dữ liệu chỉ mở host loopback khi cần debug; giao tiếp container dùng tên service/port nội bộ. Chỉ mở các thành phần đã tới bước triển khai, không khởi động toàn bộ công nghệ ngay từ đầu.

Baseline REST có thứ tự nghiệp vụ: chốt giá -> lưu PENDING và công việc -> RESERVING -> reserve -> PAYMENT_PENDING -> payment/đối soát -> CONFIRMING -> confirm Inventory -> CONFIRMED. Thiếu hàng có kết quả REJECTED bền vững trước khi phát payment. Hủy, thất bại, timeout, hết hạn và bù theo [order-lifecycle.md](order-lifecycle.md) và [năm sequence diagram](../diagrams/order-flow.md).

Callback chỉ là tín hiệu: lưu inbox rồi trả 202, worker mới đối soát Payment; polling vẫn phục hồi được nếu callback mất. Response replay có thể là snapshot cũ; phải truy vấn trạng thái hiện tại trước khi dùng làm bằng chứng hoàn tất.

## 4. Nâng cấp RabbitMQ và Saga Orchestration

Ở bước 8, Order vẫn là orchestrator; công việc được phát qua outbox thành command. Consumer ghi inbox và thay đổi nghiệp vụ bằng transaction cục bộ rồi ack; kết quả được phát qua outbox của dịch vụ sở hữu. Relay có thể phát lại sau restart, nên business key, idempotency và state/version vẫn bắt buộc. Outbox/Inbox tối thiểu đi cùng việc bật luồng nghiệp vụ RabbitMQ; bước 11 tối ưu relay, retention và quan sát vận hành, không trì hoãn bảo đảm nguyên tử tới lúc đó.

Sơ đồ sau chỉ minh họa **luồng thành công mục tiêu**, không thay thế contract cho các nhánh bù/timeout:

```mermaid
sequenceDiagram
    actor Client
    participant GW as API Gateway
    participant O as Order Service
    participant DB as order_db
    participant R as RabbitMQ
    participant I as Inventory Service
    participant P as Payment Service
    Client->>GW: POST /api/v1/orders
    GW->>O: Principal, request và key đã xác minh
    Note over O: Giá đã được quote phía server
    O->>DB: Transaction lưu PENDING và công việc
    O-->>GW: 202 orderId
    GW-->>Client: 202 Location tới GET order
    O->>DB: Transaction RESERVING và outbox ReserveInventory
    O->>R: Relay ReserveInventory
    R->>I: ReserveInventory
    Note over I: Inbox, reserve nguyên tử và outbox cùng transaction
    I->>R: InventoryReserved
    R->>O: InventoryReserved
    O->>DB: Inbox, PAYMENT_PENDING, reservationId và outbox RequestPayment
    O->>R: Relay RequestPayment
    R->>P: RequestPayment
    P->>O: GET /internal/v1/orders/orderId/payment-context
    O-->>P: 200 tiền authoritative và paymentAllowed
    Note over P: Kiểm tra closure/unique orderId, xử lý mô phỏng và lưu outbox kết quả
    P->>R: PaymentSucceeded
    R->>O: PaymentSucceeded
    O->>P: GET /internal/v1/payments/by-order/orderId
    P-->>O: 200 SUCCEEDED hiện tại
    O->>DB: Inbox, CAS CONFIRMING và outbox ConfirmInventory
    O->>R: Relay ConfirmInventory
    R->>I: ConfirmInventory
    Note over I: Inbox, kiểm tra còn hạn và xuất kho một lần
    I->>R: InventoryConfirmed
    R->>O: InventoryConfirmed
    O->>I: GET /internal/v1/inventory/reservations/by-order/orderId
    I-->>O: 200 CONFIRMED hiện tại
    O->>DB: Lưu CONFIRMED sau khi xác minh tiền và tồn
```

Nhánh bù vẫn phải đóng khả năng charge theo order, release/tombstone theo order, chờ payment hết UNKNOWN và refund/return khi cần. Không dùng event thiếu hàng/thất bại đến muộn để mở lại trạng thái cuối. Không kết thúc CANCELLED khi còn tiền SUCCEEDED chưa refund hoặc hàng CONFIRMED chưa return.

Queue/message cần durable, publisher confirms, manual consumer ack, retry có giới hạn và DLQ. Thiết kế at-least-once; không hứa exactly-once. Transport phải được chọn theo một chế độ cho mỗi action/order, không chạy REST worker và broker consumer đồng thời như hai nguồn lệnh độc lập. REST query/context vẫn dùng để đối soát.

## 5. Kiến trúc mục tiêu: nhiều replica và replication

```mermaid
flowchart TB
    Client[Frontend / Client] --> Edge[Điểm cân bằng tải Gateway]
    Edge --> GW1[Gateway replica 1]
    Edge --> GW2[Gateway replica 2]
    GW1 --> Routing[Định tuyến và chọn instance]
    GW2 --> Routing
    Routing --> Orders[Order replicas 1..N]
    Routing --> Products[Product replicas 1..N]
    Orders -->|REST quote, chọn instance| Products
    Payments[Payment replicas 1..N] -->|REST payment-context nội bộ| Orders

    MQ[RabbitMQ cluster, quorum queues]
    Orders -->|Command qua outbox| MQ
    MQ -->|Event qua inbox| Orders
    MQ -->|Command| Inventories[Inventory replicas 1..N]
    Inventories -->|Event qua outbox| MQ
    MQ -->|Command| Payments
    Payments -->|Event qua outbox| MQ
    Orders -.->|REST query và đối soát nội bộ| Inventories
    Orders -.->|REST query và đối soát nội bộ| Payments

    Orders --> ODB[(Order database riêng)]
    Products --> PPrimary[(Product MySQL primary)]
    PPrimary -->|Replication| PReplica[(Product read replica)]
    Products -.->|Chỉ truy vấn chấp nhận trễ| PReplica
    Inventories --> IDB[(Inventory database riêng)]
    Payments --> PayDB[(Payment database riêng)]
    Products -->|Cache| RPrimary[(Redis primary)]
    RPrimary -->|Replication| RReplica[(Redis replica)]
    Sentinel[Redis Sentinel quorum] -.->|Giám sát và failover cache| RPrimary
    Sentinel -.-> RReplica

    Prom[Prometheus] -.->|Scrape từng instance| GW1
    Prom -.-> GW2
    Prom -.-> Orders
    Prom -.-> Products
    Prom -.-> Inventories
    Prom -.-> Payments
    Graf[Grafana] -->|Truy vấn| Prom
```

- Gateway chỉ định tuyến API công khai Order/Product; chọn replica nội bộ phải giữ danh tính caller và quyền. Cách cấu hình danh sách instance/load balancing được chốt khi triển khai trong bộ công nghệ đã có; không thêm discovery service trong nhiệm vụ này.
- Các nhóm consumer dùng competing consumers theo queue, không broadcast mỗi command tới mọi replica. Order dùng version/lease bền vững để không có hai tiến trình phát các action mâu thuẫn.
- Quote, tồn kho, payment và đối soát đọc nguồn có thẩm quyền; read replica/cache chỉ dùng ở truy vấn chấp nhận trễ. MySQL replication không tự bảo đảm failover; cần quy trình promotion/endpoint/backup được kiểm thử.
- Redis replication/Sentinel là hướng mục tiêu; cache lỗi cần fallback có kiểm soát. Cache không được quyết định tiền hoặc chống bán vượt tồn.
- RabbitMQ quorum queue cần quorum phù hợp, dự kiến ba node khi kiểm thử mất một node. Nhiều broker trên một máy vẫn chung failure domain.
- Điểm cân bằng tải, primary database và monitoring một instance vẫn có thể là điểm lỗi đơn. Sơ đồ không tuyên bố HA toàn hệ thống.
- Chỉ công bố khả năng scaling/fault tolerance sau khi đo cùng dữ liệu/tài nguyên, latency p95/p99, throughput, error rate và bất biến dữ liệu.

## 6. Cấu hình, xác thực demo và seed

Nguồn chuẩn là [common-conventions.md](../api-contracts/common-conventions.md): TTL 300 giây, connect timeout 1 giây, request timeout 3 giây, retry backoff 1/2/4 giây, reconciliation interval 5 giây, manual review threshold 900 giây (15 phút). Mọi giá trị cấu hình được. Ngưỡng manual review không kết luận tài chính thất bại và không thay TTL của Inventory.

Demo dùng token người dùng được Gateway và đích xác minh thành customerId, cùng token nội bộ riêng từng cặp dịch vụ có allowlist quyền. Không tin header danh tính tùy ý hoặc token customer trên internal API. Không có Auth Service riêng, không lưu secret trong frontend. HTTP chỉ dành localhost/mạng demo cô lập; cơ chế này chưa có mức bảo vệ để công khai Internet.

[Seed](../database/seed-data.md) quy định năm sản phẩm, UUID Product/Inventory trùng nhau, tồn đầu và reset toàn bộ run trong môi trường thử nghiệm đã dừng. Không có API reset công khai.

## 7. Phần đã chốt và phần triển khai còn mở

Đã chốt contract v1, 10 trạng thái Order, tiền VND, xác thực demo, sáu cấu hình mặc định, seed và roadmap 12 bước tuần tự cho một người với Codex. Giữ nguyên idempotency, transaction cục bộ, đối soát, tombstone và giao dịch bù trong mọi bước; không có lịch giới hạn số tuần.

Còn phải chọn khi triển khai: phiên bản Spring Boot/Spring Cloud/Maven/image tương thích Java 21; migration và thiết kế bảng/index/lease; cấu hình instance/load balancing; binding/DLQ cùng schema kết quả cho toàn bộ command bù; cache TTL/invalidation; công cụ can thiệp MANUAL_REVIEW có audit; cách phục vụ frontend tĩnh và nền tảng CI/CD. Tracing/auto scaling chưa được gắn với công cụ mới. Không thay phần còn mở bằng cách loại bỏ cơ chế đúng đắn đã chốt. Chi tiết phụ thuộc và ma trận race condition nằm trong roadmap.
