# Kiến trúc hệ thống Distributed Shop

## 1. Mục tiêu và trạng thái thực tế

Distributed Shop là hệ thống bán hàng phân tán cho đồ án, tập trung vào tách dịch vụ, giao tiếp bất đồng bộ, nhất quán dữ liệu, kiểm soát cạnh tranh, mở rộng và chịu lỗi.

**Hiện tại:** repository chỉ có cấu trúc thư mục và tài liệu. Chưa có ứng dụng, database/schema, queue, cache, container, dashboard hoặc kiểm thử chạy được. Toàn bộ sơ đồ trong tài liệu là thiết kế dự kiến, không phải mô tả hạ tầng đã triển khai.

**Giai đoạn đầu** là baseline một instance cho mỗi dịch vụ và thành phần hạ tầng. **Kiến trúc mục tiêu** bổ sung nhiều replica, load balancing, replication và cơ chế phục hồi có kiểm chứng. Docker Compose trên một máy phục vụ demo; tự nó không cung cấp khả năng chịu lỗi khi mất cả máy chủ.

## 2. Ranh giới trách nhiệm và dữ liệu

| Thành phần | Trách nhiệm | Dữ liệu sở hữu dự kiến |
| --- | --- | --- |
| API Gateway | Điểm vào REST, định tuyến, chính sách truy cập và timeout ở biên | Không sở hữu dữ liệu nghiệp vụ |
| Order Service | Vòng đời đơn hàng, điều phối Saga, lưu tiến độ xử lý | `order_db`: đơn hàng, chi tiết đơn, trạng thái Saga, outbox/inbox khi triển khai |
| Product Service | Danh mục, thông tin và giá sản phẩm | `product_db`: sản phẩm và dữ liệu danh mục |
| Inventory Service | Tồn kho, giữ hàng, xác nhận giữ hàng và giải phóng giữ hàng | `inventory_db`: số lượng, reservation, dữ liệu kiểm soát cạnh tranh |
| Payment Service | Giao dịch thanh toán mô phỏng, idempotency và hoàn tiền mô phỏng | `payment_db`: payment, idempotency record, trạng thái hoàn tiền |
| Redis | Cache dữ liệu đọc sản phẩm; chính sách TTL/invalidation cần được định nghĩa | Dữ liệu dẫn xuất, không phải nguồn tồn kho chuẩn |
| RabbitMQ | Truyền command/event bất đồng bộ của Saga | Message trong queue; không thay thế trạng thái Saga trong database |
| Prometheus / Grafana | Thu thập metrics / truy vấn và hiển thị metrics | Dữ liệu quan sát, không sở hữu dữ liệu bán hàng |

Mỗi dịch vụ chỉ truy cập database của mình. Dùng chung MySQL instance ở giai đoạn đầu là chia sẻ hạ tầng, không chia sẻ quyền sở hữu bảng. Tách tài khoản và quyền theo database; không join hoặc tạo khóa ngoại xuyên dịch vụ. Gateway không kết nối trực tiếp MySQL, Redis hoặc tham gia điều phối Saga.

REST phục vụ truy vấn và thao tác cần phản hồi trực tiếp. Order dự kiến gọi Product để lấy dữ liệu sản phẩm/giá và lưu snapshot vào đơn hàng. Inventory là nơi quyết định có giữ được hàng hay không; kết quả hiển thị từ cache hoặc truy vấn tồn kho trước đó không bảo đảm còn hàng lúc đặt đơn.

## 3. Thiết kế giai đoạn đầu

Mỗi dịch vụ có một instance; một RabbitMQ node, một Redis instance và một MySQL instance chứa bốn database riêng. Chưa có replication, failover tự động hoặc load balancing giữa nhiều instance. Gateway ở giai đoạn này chỉ định tuyến tới từng dịch vụ.

```mermaid
flowchart TB
    User[Người dùng] --> FE[Frontend :3000]
    FE -->|REST| GW[API Gateway :8080]
    GW -->|REST| Order[Order Service :8081]
    GW -->|REST| Product[Product Service :8082]
    GW -->|REST theo contract| Inventory[Inventory Service :8083]
    GW -->|REST theo contract| Payment[Payment Service :8084]
    Order -->|REST lấy sản phẩm và giá| Product

    Order -->|Command| MQ[RabbitMQ :5672 / UI :15672]
    MQ -->|Command và event| Order
    MQ -->|Command| Inventory
    Inventory -->|Event| MQ
    MQ -->|Command| Payment
    Payment -->|Event| MQ

    subgraph MYSQL[MySQL instance :3306]
        ODB[(order_db)]
        PDB[(product_db)]
        IDB[(inventory_db)]
        PayDB[(payment_db)]
    end
    Order --> ODB
    Product --> PDB
    Inventory --> IDB
    Payment --> PayDB
    Product -->|Cache đọc| Redis[(Redis :6379)]

    Prom[Prometheus :9090] -.->|Scrape metrics| GW
    Prom -.->|Scrape metrics| Order
    Prom -.->|Scrape metrics| Product
    Prom -.->|Scrape metrics| Inventory
    Prom -.->|Scrape metrics| Payment
    Graf[Grafana host :3001] -->|Truy vấn metrics| Prom
```

Các cạnh Gateway tới Inventory/Payment thể hiện khả năng định tuyến theo contract được nhóm thống nhất. Thao tác thay đổi reservation và thanh toán thuộc luồng Saga nội bộ; không công khai API quản trị hoặc command nội bộ cho client chỉ vì có đường định tuyến trong sơ đồ.

Prometheus chủ động scrape endpoint metrics của ứng dụng; Grafana truy vấn Prometheus. Việc bật endpoint, cấu hình scrape, dashboard và exporter cho hạ tầng sẽ thực hiện sau. Sơ đồ chưa hàm ý các thành phần đã phát metrics.

Port quy ước: Gateway 8080, Order 8081, Product 8082, Inventory 8083, Payment 8084, Frontend 3000, MySQL 3306, RabbitMQ 5672/15672, Redis 6379, Prometheus 9090 và Grafana 3001 trên host (dự kiến container port 3000). Port nội bộ giữa container và port công khai trên host phải phân biệt trong Compose. Các thành phần dữ liệu/quản trị chỉ mở host port khi cần demo cục bộ.

## 4. Saga đặt hàng dự kiến

Chọn **orchestration**: Order Service lưu trạng thái Saga và quyết định command tiếp theo. HTTP tạo đơn có thể trả `202 Accepted` cùng `orderId` sau khi đã lưu đơn chờ và ý định phát message một cách bền vững. Đây là contract dự kiến, chưa phải API đã triển khai. Client truy vấn trạng thái đơn qua Gateway.

```mermaid
sequenceDiagram
    actor Client
    participant GW as API Gateway
    participant O as Order Service
    participant DB as order_db
    participant R as RabbitMQ
    participant I as Inventory Service
    participant P as Payment Service
    Client->>GW: Tạo đơn với Idempotency-Key
    GW->>O: Chuyển tiếp yêu cầu
    O->>DB: Transaction lưu PENDING và outbox ReserveInventory
    O-->>GW: 202 Accepted cùng orderId
    GW-->>Client: Trạng thái đang xử lý
    O->>R: Relay phát ReserveInventory từ outbox
    R->>I: ReserveInventory
    alt Không giữ được hàng
        I->>R: InventoryRejected
        R->>O: InventoryRejected
        O->>DB: Lưu REJECTED
    else Đã giữ hàng
        I->>R: InventoryReserved
        R->>O: InventoryReserved
        O->>DB: Lưu tiến độ và outbox RequestPayment
        O->>R: Relay phát RequestPayment
        R->>P: RequestPayment
        alt Thanh toán thành công
            P->>R: PaymentSucceeded
            R->>O: PaymentSucceeded
            O->>DB: Lưu tiến độ và outbox ConfirmInventory
            O->>R: Relay phát ConfirmInventory
            R->>I: ConfirmInventory
            I->>R: InventoryConfirmed
            R->>O: InventoryConfirmed
            O->>DB: Lưu CONFIRMED
        else Thanh toán bị từ chối dứt điểm
            P->>R: PaymentFailed
            R->>O: PaymentFailed
            O->>DB: Lưu COMPENSATING và outbox ReleaseInventory
            O->>R: Relay phát ReleaseInventory
            R->>I: ReleaseInventory
            I->>R: InventoryReleased
            R->>O: InventoryReleased
            O->>DB: Lưu CANCELLED
        end
    end
```

Sơ đồ rút gọn các transaction cục bộ, outbox và inbox của Inventory/Payment. Khi triển khai, thay đổi dữ liệu nghiệp vụ và bản ghi outbox phải cùng transaction cục bộ; consumer ghi nhận message đã xử lý cùng thay đổi dữ liệu rồi mới ack. Outbox relay có thể phát trùng khi restart; xử lý idempotent vẫn bắt buộc.

- Giữ hàng và kiểm tra số lượng phải nguyên tử tại Inventory, dùng cập nhật có điều kiện, khóa hoặc optimistic locking phù hợp; không dựa vào cache để ngăn bán vượt tồn kho.
- Idempotency của HTTP và message là hai lớp khác nhau. Payment cần khóa nghiệp vụ/unique constraint để nhiều event khác nhau cho cùng yêu cầu không tạo nhiều giao dịch. Cùng idempotency key nhưng payload khác phải bị từ chối theo contract.
- Queue và message cần cấu hình bền vững, publisher confirms, consumer ack, retry có giới hạn và DLQ. Thiết kế theo giao nhận at-least-once; không hứa exactly-once xuyên dịch vụ.
- Timeout thanh toán là trạng thái chưa biết, không đồng nghĩa `PaymentFailed`. Saga cần đối soát trạng thái và xử lý event đến muộn trước khi quyết định bù.
- Sau khi thanh toán thành công, chỉ đánh dấu đơn `CONFIRMED` khi Inventory đã xác nhận giữ hàng. Nếu xác nhận thất bại dứt điểm hoặc reservation đã hết hạn, cần luồng hoàn tiền và giải phóng phần giữ hàng còn lại; chờ xác nhận bù trước khi kết thúc đơn.
- Luồng hoàn tiền, hủy đơn và reservation hết hạn chưa được vẽ chi tiết. Contract và state machine phải được chốt trước triển khai, bao gồm retry thao tác bù và trạng thái cần can thiệp khi bù chưa thành công.
- Reservation đang chờ thanh toán cần chính sách gia hạn/hết hạn phối hợp với Saga; không tự động nhả hàng rồi bỏ qua kết quả thanh toán đến muộn.
- Hệ thống đạt nhất quán cuối cùng giữa các dịch vụ. Client phải nhìn thấy trạng thái đang xử lý; restart không được làm mất tiến độ Saga.

## 5. Kiến trúc mục tiêu

Các khối sau thể hiện định hướng mở rộng, chưa là cấu hình đã lựa chọn hoàn chỉnh. Cơ chế cân bằng tải giữa Gateway và các replica dịch vụ phải được chọn rõ (discovery, danh sách instance hoặc proxy nội bộ); tăng số container không tự tạo cân bằng tải.

```mermaid
flowchart TB
    Client[Frontend / Client] --> Edge[Reverse proxy / Load balancer]
    Edge --> GW1[Gateway replica 1]
    Edge --> GW2[Gateway replica 2]
    GW1 --> Routing[Định tuyến và cân bằng tải tới instance]
    GW2 --> Routing

    subgraph SERVICES[Các nhóm dịch vụ mở rộng độc lập]
        Orders[Order replicas 1..N]
        Products[Product replicas 1..N]
        Inventories[Inventory replicas 1..N]
        Payments[Payment replicas 1..N]
    end
    Routing --> Orders
    Routing --> Products
    Routing --> Inventories
    Routing --> Payments
    Orders -->|REST qua cơ chế chọn instance| Products

    MQ[RabbitMQ cluster / quorum queues]
    Orders -->|Command| MQ
    MQ -->|Command và event| Orders
    MQ -->|Command| Inventories
    Inventories -->|Event| MQ
    MQ -->|Command| Payments
    Payments -->|Event| MQ

    Orders --> ODB[(Order database riêng)]
    Products --> PPrimary[(Product MySQL primary)]
    PPrimary -->|Replication| PReplica[(Product read replica)]
    Products -.->|Đọc cho phép trễ| PReplica
    Inventories --> IDB[(Inventory database riêng)]
    Payments --> PayDB[(Payment database riêng)]
    Products -->|Cache| RPrimary[(Redis primary)]
    RPrimary -->|Replication| RReplica[(Redis replica)]
    Sentinel[Redis Sentinel quorum] -.->|Giám sát và điều phối failover| RPrimary
    Sentinel -.->|Giám sát và điều phối failover| RReplica

    Prom[Prometheus] -.->|Scrape từng instance| GW1
    Prom -.->|Scrape từng instance| GW2
    Prom -.->|Scrape từng instance| Orders
    Prom -.->|Scrape từng instance| Products
    Prom -.->|Scrape từng instance| Inventories
    Prom -.->|Scrape từng instance| Payments
    Graf[Grafana] -->|Truy vấn| Prom
```

- Gateway và dịch vụ cần tránh giữ session hoặc tiến độ nghiệp vụ chỉ trong bộ nhớ. Nhiều Order replica cùng xử lý Saga cần khóa/version trạng thái, correlation và chống xử lý trùng trong database.
- Cạnh message đến nhóm replica biểu diễn competing consumers trên queue của từng loại command/event; không giả định mỗi message được broadcast tới mọi replica. Binding, routing key, event subscription và DLQ phải được mô tả trong contract.
- Product read replica chỉ phục vụ truy vấn chấp nhận replication lag; thao tác ghi và đọc cần nhất quán sau ghi phải đi primary theo chính sách. Tồn kho và payment không đọc replica trễ để quyết định nghiệp vụ.
- Replication MySQL không tự cung cấp failover. Cơ chế promotion, đổi endpoint, backup/restore và kiểm thử phục hồi cần được thiết kế riêng. Sơ đồ chỉ minh họa replication Product; database Order/Inventory/Payment chưa được mô tả là HA.
- Redis replica không tự bảo đảm failover; hướng dự kiến là Sentinel có quorum và client hỗ trợ. Cache miss hoặc Redis lỗi cần fallback có kiểm soát về MySQL, giới hạn tải để tránh làm quá tải database.
- RabbitMQ cluster với quorum queues cần cấu hình quorum phù hợp (dự kiến ba node để thử mất một node), durable messages, confirms và kiểm thử mất node. Nhiều broker container trên một máy không chịu được sự cố mất máy.
- Timeout, retry giới hạn kèm backoff, circuit breaker và health/readiness cần được thiết kế theo từng lời gọi. Không retry mù thao tác ghi; phải có idempotency và giới hạn tổng thời gian xử lý.
- Reverse proxy, MySQL primary và hệ thống quan sát vẫn có thể là điểm lỗi đơn nếu chỉ có một instance. Sơ đồ mục tiêu chưa tuyên bố HA toàn hệ thống; HA nhiều máy cần thêm failure domain và cơ chế failover được kiểm thử.

## 6. Lộ trình và bằng chứng kiểm thử

| Giai đoạn | Kết quả cần có | Bằng chứng |
| --- | --- | --- |
| Hiện tại | Cấu trúc, phân công, quy tắc, thiết kế | Kiểm tra file/thư mục, Git và tài liệu |
| Baseline | Một instance mỗi thành phần, REST/Saga, dữ liệu riêng, idempotency | Unit/integration/contract test; đặt đơn thành công, thất bại và bù |
| Quan sát | Metrics và dashboard, correlation ID | Theo dõi request, message, tồn kho, payment và tiến độ Saga |
| Mở rộng | Nhiều instance, load balancing, replication có chính sách đọc | JMeter so sánh cùng tài nguyên và dữ liệu; throughput, p95/p99, error rate |
| Chịu lỗi | Phục hồi khi restart, gián đoạn và message trùng/đến muộn | Kịch bản fault tolerance, kiểm tra bất biến và trạng thái cuối |

Tài nguyên kiểm thử đặt tại `tests/scalability/`, `tests/concurrency/` và `tests/fault-tolerance/`. Cần đo không bán vượt tồn kho, không thanh toán trùng và Saga không mất tiến độ sau restart. Ghi rõ cấu hình máy, số replica, dữ liệu, thời lượng, tải và tiêu chí đạt trước khi kết luận hệ thống có khả năng mở rộng hoặc chịu lỗi.

## 7. Các quyết định còn mở

- Bộ phiên bản Spring Boot/Spring Cloud, Maven và Docker image tương thích Java 21; chỉ xác minh và chốt ở nhiệm vụ khởi tạo ứng dụng.
- API/event schema, trạng thái Saga đầy đủ, mô hình reservation, chính sách timeout/hết hạn và quy tắc hoàn tiền mô phỏng.
- Cấu trúc Maven, migration, cơ chế discovery/load balancing, chính sách cache và replication/failover cụ thể.
- Frontend framework, người phụ trách, xác thực/phân quyền và phạm vi endpoint được công khai.
- Chỉ số mục tiêu về tải, độ trễ, thời gian phục hồi và mức mất dữ liệu chấp nhận được cho từng kịch bản demo.

Các quyết định này cần bổ sung vào `docs/api-contracts/`, `docs/database/` hoặc tài liệu kiến trúc trước phần triển khai tương ứng. Không đưa mật khẩu thật hoặc token vào cấu hình, tài liệu hay sơ đồ.
