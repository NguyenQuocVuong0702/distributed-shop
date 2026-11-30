# Product Service

Java 21, Spring Boot 4.1.3, Maven Wrapper 3.9.16; package `com.distributedshop.product`, port 8082. Bộ phiên bản và nguồn kiểm chứng tại [java-platform.md](../docs/architecture/java-platform.md). Phạm vi chỉ có catalog/price quote theo [Product Contract](../docs/api-contracts/product-service.md); không có CRUD quản trị, tồn kho hoặc cache Redis.

## Source code

```text
src/main/java/com/distributedshop/product/
├── ProductApplication.java
├── config/       (JSON strict, clock, database boundary, security chain)
├── controller/   (ba endpoint, validation phân trang)
├── service/      (snapshot quote, tính tiền VND)
├── repository/   (JPA và query batch)
├── entity/       (Product, không trả trực tiếp qua API)
├── dto/          (request/response/error, UUID, timestamp)
├── exception/    (lỗi nghiệp vụ và HTTP mapping)
└── security/     (opaque digest registry, bearer/correlation filters)
src/main/resources/db/migration/
├── V1__create_products.sql
└── V2__seed_products.sql
src/test/         (Unit Test và Integration Test MySQL/HTTP thực)
```

## Database và migration

Ứng dụng chỉ kết nối `product_db` bằng `product_user`. URL/username có guard trước khởi tạo datasource; khởi động còn xác minh catalog, CURRENT_USER và primary không read-only. Một datasource primary, không read replica hoặc router. `ddl-auto=validate`, Open Session in View tắt, Flyway clean bị khóa và không baseline tự động trên schema có sẵn.

Bảng products gồm UUID CHAR(36) lowercase v4, name VARCHAR(200), description VARCHAR(2000) nullable, unit_price BIGINT giới hạn 0..9000000000000, currency CHAR(3) chỉ VND, status ACTIVE/INACTIVE, price_version BIGINT từ 1, updated_at DATETIME(3) UTC. Có CHECK constraints và index (status, product_id).

V1 tạo bảng; V2 nạp đúng năm UUID/tên/giá/status/priceVersion/timestamp từ [seed-data.md](../docs/database/seed-data.md). Description được chọn null theo đặc tả. Không có cột tồn kho. Flyway chỉ áp mỗi migration một lần; không có initializer ghi lại dữ liệu mỗi restart. Không sửa migration đã áp trên demo để né checksum; tạo migration mới khi được yêu cầu thay schema.

List và detail chỉ đọc ACTIVE. Quote kiểm tra batch 1..50 dòng, UUID v4, quantity 1..999, không trùng ID; đọc toàn bộ bằng một query trong transaction REPEATABLE READ chỉ đọc. Trả theo thứ tự input; thiếu/inactive từ chối toàn batch. Tính bằng long với multiplyExact/addExact và giới hạn VND; không float/double. Timestamp JSON luôn UTC với ba chữ số millisecond.

## Cấu hình và bảo mật

Từ gốc workspace, tạo MySQL .env nếu chưa có rồi bổ sung credential Product:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\infrastructure\mysql\Initialize-LocalEnv.ps1
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\product-service\Initialize-DemoConfig.ps1
```

Helper Product chỉ append key thiếu vào .env, không thay byte/password có sẵn; lần sau kiểm tra cặp token/digest rồi no-op. Nếu key có sẵn bị rỗng, trùng hoặc mismatch, dừng để xử lý cấu hình, không tự rotate. Giá trị không được in. Token/digest thật chỉ nằm trong .env được Git bỏ qua, không nằm trong source/image/log.

| Cấu hình | Ý nghĩa |
| --- | --- |
| PRODUCT_DB_HOST / PRODUCT_DB_PORT | Host primary và port, mặc định 127.0.0.1/3306 khi chạy host; Compose đặt mysql/3306 |
| PRODUCT_DB_PASSWORD | Password product_user từ hạ tầng hiện có, bắt buộc |
| DEMO_CUSTOMER_A_TOKEN_SHA256 / DEMO_CUSTOMER_B_TOKEN_SHA256 | Digest 64 hex cho hai principal CUSTOMER cố định theo common conventions |
| ORDER_TO_PRODUCT_TOKEN_SHA256 | Digest riêng cho service:order, chỉ được price-quotes |
| PRODUCT_PORT | Host debug port Compose, mặc định 8082, chỉ bind 127.0.0.1 |
| PRODUCT_CPUS / PRODUCT_MEMORY_LIMIT | Mặc định 1 CPU / 512m |
| HTTP_CONNECT_TIMEOUT_SECONDS / HTTP_REQUEST_TIMEOUT_SECONDS | 1/3 giây, cấu hình connect/socket timeout Connector/J |
| FRONTEND_ORIGIN | Origin CORS chính xác, mặc định http://localhost:3000; chỉ route public, không wildcard/cookie auth |

Container Product chỉ nhận password của product_user và ba digest; không nhận root password hoặc token plaintext. Digest thiếu/sai/không riêng biệt làm startup thất bại, không chuyển anonymous. UserDetails/password login, session, Basic/form và CRUD bị tắt. Header tự khai X-Caller/X-Customer-ID không thay danh tính xác minh; security errors và validation errors dùng chung error envelope. Không log request body/Authorization/digest hoặc trả SQL/stack trace.

Thiết kế auth chỉ dành local demo, chưa phải production: HTTP không mã hóa đường truyền, Docker admin có thể đọc environment và bearer bị lộ có thể bị phát lại. Không có Auth Service riêng, không thêm OAuth/JWT ngoài contract.

## Build và kiểm thử

Yêu cầu JDK 21, Docker Engine Linux containers và truy cập Maven Central. Từ gốc:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\product-service\Test-Product.ps1
```

Script chạy Maven Wrapper `verify`, dùng cache `.m2` trong workspace và Docker context hiện tại. Không đọc .env demo. Integration Test tự tạo MySQL 8.4.13.1 với product_db/product_user và credential ngẫu nhiên, data directory tmpfs riêng; không mount, reset hoặc xóa volume MySQL demo. Testcontainers dọn đúng container test của nó. Test không được skip khi thiếu Docker: cần sửa môi trường rồi chạy lại, không báo integration đã đạt.

Unit Test kiểm tra tiền, snapshot logic, chống dòng trùng và digest registry. Integration Test chạy HTTP thật trên random port: seed/pagination/schema, UUID/missing/inactive, quote một/nhiều sản phẩm, giá 0/biên/tổng quá giới hạn, validation/unknown field, token/quyền, correlation/error, constraint database, snapshot khi giá thay đổi đồng thời, Flyway rerun và application context restart. Các ca sửa dữ liệu chỉ xảy ra trong MySQL test. Report XML/text ở `target/surefire-reports`, không commit target.

Lượt nghiệm thu nhiệm vụ 05 đạt 70/70 test (24 Unit Test, 46 Integration Test), không skip. Đã kiểm tra thêm CORS, primary bị gián đoạn trả 503 rồi phục hồi, và HTTP trên container demo sau restart. Kết quả, số liệu tài nguyên và danh sách file nằm trong [verification-report.md](verification-report.md).

Có thể chạy trực tiếp `product-service/mvnw.cmd -f product-service/pom.xml verify` khi JAVA_HOME và Docker host đã cấu hình. Native run ứng dụng cần export password/digest từ cấu hình riêng vào environment, không có credential mặc định. Không dùng `java -jar` kèm password/token trên command line. Docker là cách chạy demo được hướng dẫn chính.

## Docker và readiness

```powershell
docker compose --project-name distributed-shop config --quiet
docker compose --project-name distributed-shop build product-service
docker compose --project-name distributed-shop up -d --wait --wait-timeout 180 product-service
docker compose --project-name distributed-shop ps
```

Dockerfile multi-stage JDK/JRE Java 21, runtime non-root uid 10001. Build context dùng allowlist .dockerignore, chỉ có POM/wrapper/src main; không mang .env, tests, .git hoặc host target vào image. Container chờ MySQL healthy, giới hạn RAM/CPU, pool tối đa 5 connection và Serial GC để tiết kiệm RAM. MySQL volume hiện có được giữ nguyên.

Builder cài unzip để Maven Wrapper dùng đúng file zip đã pin SHA-256; nếu thiếu unzip, Wrapper Unix tự đổi sang tar.gz và checksum của zip sẽ không khớp. Không bỏ kiểm tra checksum để xử lý lỗi này.

Actuator chỉ expose health với show-details=never; `/actuator/health/readiness` gồm trạng thái app và database, `/actuator/health/liveness` kiểm tra app. Health endpoints là vận hành, không phải API nghiệp vụ; chỉ trả status tối thiểu và không yêu cầu bearer để Docker healthcheck dùng được. Các actuator endpoint khác bị chặn. Port debug chỉ trên loopback, không coi đó là bảo vệ production.

## API và smoke test

| Endpoint | Credential | Kết quả |
| --- | --- | --- |
| GET /api/v1/products?page=0&size=20 | CUSTOMER | 200 data array và meta, productId ASC |
| GET /api/v1/products/{productId} | CUSTOMER | 200 detail hoặc 400 INVALID_ID/404 PRODUCT_NOT_FOUND |
| POST /internal/v1/products/price-quotes | service:order | 200 quote, 400 validation/unknown field, 404 missing, 422 inactive/amount range |

Không yêu cầu Idempotency-Key cho POST quote chỉ đọc. X-Correlation-ID được sinh nếu thiếu, truyền lại nếu UUID v4 hợp lệ, sai/trùng header trả 400 INVALID_HEADER cùng ID mới hợp lệ. Auth thiếu/sai trả 401; credential hợp lệ sai quyền trả 403. JSON không cho coercion float/string/boolean sang quantity integer.

Ví dụ body quote, không có giá do client gửi:

```json
{"items":[{"productId":"22222222-2222-4222-8222-222222222222","quantity":2}]}
```

Chạy HTTP thật và kiểm tra dữ liệu qua restart:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\product-service\Smoke-Product.ps1 -Restart
docker stats --no-stream (docker compose --project-name distributed-shop ps -q product-service)
```

Smoke script đọc token cục bộ nhưng chỉ in status/response, không in request header hoặc credential; kiểm tra ba API và một số lỗi auth/UUID. Với -Restart, chỉ restart Product rồi so sánh nguyên response list trước/sau và xác minh MySQL container không đổi. Cần dừng client ghi hoặc tác vụ vận hành trước khi test restart; service hiện không có API ghi sản phẩm.

## Giới hạn phạm vi

Đã triển khai Product Contract, chưa phải hệ thống đặt hàng hoàn chỉnh. Không có Inventory/Order/Payment/Gateway/RabbitMQ, cache hoặc migration của dịch vụ khác. Kết nối sau Gateway và tương thích runtime Gateway chỉ được xác minh khi đến bước tương ứng. Trong nhiệm vụ này không đổi tài liệu API Contract hoặc luật nghiệp vụ.
