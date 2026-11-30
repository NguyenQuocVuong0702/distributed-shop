# Nghiệm thu Product Service — nhiệm vụ 05

Kiểm tra ngày 2026-11-30, khoảng 13:00 UTC+07:00 tại workspace hiện tại. Chỉ triển khai Product và hạ tầng cần thiết; không commit hoặc push.

## Nền tảng và phạm vi

- Java 21, Spring Boot 4.1.3, Maven 3.9.16, Maven Wrapper 3.3.4; Testcontainers 2.0.5. Maven distribution có SHA-256 được pin. [Quyết định phiên bản và nguồn chính thức](../docs/architecture/java-platform.md).
- Package `com.distributedshop.product`, port 8082; các package config, controller, service, repository, entity, dto, exception, security được tách riêng. DTO không trả JPA Entity.
- Đã triển khai ba API Product v1, validation strict, tiền VND integer, batch quote từ primary trong transaction REPEATABLE READ, tính tiền phía server và kiểm tra tràn/giới hạn.
- Opaque bearer được so digest SHA-256 với cấu hình server: CUSTOMER cho catalog, service:order cho quote; thiếu/sai/trùng digest làm startup thất bại. Không tin header danh tính client. CORS chỉ cho public API từ origin cấu hình, không cho internal preflight.
- Các API Contract, seed-data và script hạ tầng MySQL hiện có được giữ nguyên. Không triển khai Inventory/Order/Payment/Gateway/RabbitMQ.

## Database thực tế

Ứng dụng kết nối `product_db` bằng `product_user`; truy vấn kiểm tra trả `product_user@%`, primary `read_only=0`, session timezone `+00:00`. SHOW GRANTS chỉ có USAGE cấp server và quyền trên đúng `product_db`, không có quyền database của service khác. Runtime guard kiểm tra datasource trước khi tạo bean và kiểm tra primary khi khởi động.

Flyway history có đúng hai version thành công:

| Version | Migration | Kết quả |
| --- | --- | --- |
| 1 | V1__create_products.sql | success=1 |
| 2 | V2__seed_products.sql | success=1 |

`products`: product_id CHAR(36) UUID v4 làm primary key; name VARCHAR(200); description VARCHAR(2000) nullable; unit_price BIGINT 0..9000000000000; currency CHAR(3) VND; status ACTIVE/INACTIVE; price_version BIGINT từ 1; updated_at DATETIME(3) UTC. Có CHECK và index (status, product_id). Hibernate `ddl-auto=validate`, không tự tạo schema; Flyway clean bị khóa.

SQL audit xác nhận 5 row và 5 productId khác nhau, đúng năm seed chính thức, tất cả ACTIVE; giá lần lượt 250000, 150000, 500000, 200000, 50000 VND; priceVersion lần lượt 3, 1, 1, 1, 1; updatedAt cùng `2026-11-30T02:00:00.000Z`, description null. Không có dữ liệu tồn kho trong Product.

## Build và kiểm thử

Lệnh: `powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\product-service\Test-Product.ps1`, chạy Maven Wrapper `verify` với JDK 21. Kết quả **BUILD SUCCESS**, 70 test pass, 0 failure, 0 error, 0 skipped; lượt cuối khoảng 34.950 giây.

| Suite | Test pass |
| --- | --- |
| MoneyTest | 12 |
| ProductServiceTest | 5 |
| TokenRegistryTest | 7 |
| ProductApiIntegrationTest | 46 |
| Tổng | 70 |

Integration Test dùng MySQL 8.4.13.1 riêng trên tmpfs, product_db/product_user và credential ngẫu nhiên; không dùng .env demo, không mount hoặc xóa volume demo. Kiểm tra đủ các tình huống yêu cầu: seed/list/pagination/thứ tự, detail/UUID/missing/inactive, quote một/nhiều sản phẩm, quantity sai kiểu/miền, trùng ID, unknown field/giá client, giá 0/biên/quá miền, token/quyền, correlation/error, constraints, Flyway rerun và restart không ghi đè dữ liệu đã sửa trong database test. Có kiểm tra writer đổi giá đồng thời nhưng quote vẫn giữ snapshot nhất quán; database test bị pause trả 503 không lộ SQL rồi phục hồi.

Docker image `distributed-shop/product-service:0.1.0` build thành công bằng Dockerfile multi-stage. JAR trong image được build bằng Wrapper, runtime JRE 21, uid `10001:10001`.

## HTTP thực tế

Chạy `Smoke-Product.ps1 -Restart` với token đọc riêng từ .env; không in Authorization hoặc credential. Kết quả từ container demo:

| Request | Status | Response đã kiểm tra |
| --- | --- | --- |
| GET /api/v1/products | 200 | data gồm đúng 5 ACTIVE, productId ASC; meta page=0, size=20, totalElements=5, totalPages=1 |
| GET /api/v1/products/22222222-2222-4222-8222-222222222222 | 200 | Bàn phím demo, unitPrice=250000, priceVersion=3 |
| POST /internal/v1/products/price-quotes | 200 | Hai dòng quantity 2 và 3; lineAmount 500000 và 450000; totalAmount=950000 VND |
| GET catalog thiếu token | 401 | UNAUTHENTICATED |
| GET catalog token sai | 401 | UNAUTHENTICATED |
| POST quote bằng CUSTOMER | 403 | FORBIDDEN |
| GET detail với not-a-uuid | 400 | INVALID_ID |

Detail response thực tế:

```json
{"data":{"productId":"22222222-2222-4222-8222-222222222222","name":"Bàn phím demo","description":null,"unitPrice":250000,"currency":"VND","status":"ACTIVE","priceVersion":3,"updatedAt":"2026-11-30T02:00:00.000Z"}}
```

Quote response thực tế:

```json
{"data":{"items":[{"productId":"22222222-2222-4222-8222-222222222222","productName":"Bàn phím demo","quantity":2,"unitPrice":250000,"lineAmount":500000,"priceVersion":3},{"productId":"22222222-2222-4222-8222-222222222223","productName":"Chuột demo","quantity":3,"unitPrice":150000,"lineAmount":450000,"priceVersion":1}],"currency":"VND","totalAmount":950000,"pricedAt":"2026-11-30T06:00:01.332Z"}}
```

Error response thực tế:

```json
{"error":{"code":"INVALID_ID","message":"ID phải là UUID v4 lowercase hợp lệ.","details":[],"timestamp":"2026-11-30T06:00:01.377Z","correlationId":"1dcae788-50a0-48cc-bd17-8f32957d497d"}}
```

Các response có X-Correlation-ID; timestamp UTC ba chữ số millisecond. Response không chứa stack trace hoặc SQL. Report XML/text và log build nằm trong target bị Git bỏ qua.

## Container, persistence và tài nguyên

- Product: running / healthy; readiness trả `{"status":"UP"}`; port debug chỉ `127.0.0.1:8082`; giới hạn 1 CPU, 512 MiB RAM, 128 PID.
- MySQL: running / healthy, giữ nguyên container `d686ce4834ef...` và named volume `distributed-shop_mysql_data`. Thời điểm tạo container `2026-11-30T04:46:46.709482226Z`, start `2026-11-30T04:49:34.897080191Z` không đổi sau triển khai Product.
- Restart riêng Product rồi so sánh nguyên JSON danh sách trước/sau: giống hệt, vẫn đúng 5 seed, không trùng hoặc ghi đè. Kiểm thử isolated còn sửa giá rồi tạo lại application context để chứng minh Flyway không ghi đè row đã thay đổi. Không sửa seed demo để kiểm thử.

Ba mẫu `docker stats --no-stream` sau HTTP/restart, khoảng 06:00:37..41 UTC, tải gần nghỉ:

| Container | CPU các mẫu | RAM |
| --- | --- | --- |
| Product | 0.24%, 0.16%, 0.19% | 257.2 MiB / 512 MiB (50.23%) |
| MySQL hiện có | 0.51%, 0.54%, 0.49% | 449.8 MiB / 1 GiB (~43.93%) |

Đây là số đo tức thời, chưa phải benchmark tải hoặc cam kết tài nguyên production.

## Lỗi đã xử lý và giới hạn

- Testcontainers JDBC URL có thể chưa có query string: ghép dấu `?`/`&` đúng trước cấu hình UTC/timeout.
- Builder Linux thiếu unzip làm Wrapper chọn tar.gz trong khi checksum pin cho zip: cài unzip, giữ kiểm tra checksum.
- Spring Framework 7 thay signature CorsProcessor và xử lý riêng internal preflight không có cấu hình: điều chỉnh adapter, bảo đảm lỗi CORS cũng dùng common error envelope; regression đã pass.
- Script audit PowerShell ban đầu đọc sai mảng mount nên báo nhầm MySQL thay đổi; kiểm tra lại trực tiếp ID, created/start time và named volume xác nhận MySQL không thay đổi. Thu log stderr JVM cũng được chuyển vào file audit riêng để tránh PowerShell coi thông báo JAVA_TOOL_OPTIONS là lỗi lệnh.
- Không có mâu thuẫn nghiệp vụ cần thay API Contract. Một số câu trạng thái lịch sử “chưa triển khai” trong đặc tả/AGENTS chưa được sửa trong phạm vi triển khai này; trạng thái hiện tại nằm ở README gốc và README module.
- Auth hiện chỉ phục vụ localhost/mạng demo kiểm soát, bearer qua HTTP không phù hợp Internet. Chưa kiểm thử tích hợp runtime Gateway/Order vì các module đó chưa được triển khai. CI/CD và kiểm thử toàn hệ thống ở bước sau.

## File và Git

Sửa `.env.example`, `README.md`, `docker-compose.yml`; bổ sung cục bộ các token/digest còn thiếu vào `.env` sau khi kiểm tra, giữ nguyên cấu hình cũ. `.env`, `.m2/` và `product-service/target/` được Git bỏ qua. Helper cấu hình chạy lại không thay nội dung .env. Scan repository và log Product không phát hiện giá trị credential cục bộ; Docker context loại trừ secrets.

Git trên nhánh `feature/order-gateway`: 3 file tracked modified; các file mới bên dưới untracked, không stage, commit hoặc push. `git diff --check` đạt; Git index không đổi. `git diff --stat` cho file tracked: 3 files changed, 75 insertions(+), 7 deletions(-); file untracked không xuất hiện trong stat mặc định.

Danh sách file mới đầy đủ:

```text
docs/architecture/java-platform.md
product-service/.dockerignore
product-service/.gitattributes
product-service/.mvn/wrapper/maven-wrapper.properties
product-service/Dockerfile
product-service/Initialize-DemoConfig.ps1
product-service/README.md
product-service/Smoke-Product.ps1
product-service/Test-Product.ps1
product-service/verification-report.md
product-service/mvnw
product-service/mvnw.cmd
product-service/pom.xml
product-service/src/main/java/com/distributedshop/product/ProductApplication.java
product-service/src/main/java/com/distributedshop/product/config/ApiConfiguration.java
product-service/src/main/java/com/distributedshop/product/config/DatabaseBoundary.java
product-service/src/main/java/com/distributedshop/product/config/SecurityConfiguration.java
product-service/src/main/java/com/distributedshop/product/controller/ProductController.java
product-service/src/main/java/com/distributedshop/product/dto/ApiResponse.java
product-service/src/main/java/com/distributedshop/product/dto/ErrorResponse.java
product-service/src/main/java/com/distributedshop/product/dto/PriceQuoteRequest.java
product-service/src/main/java/com/distributedshop/product/dto/PriceQuoteResponse.java
product-service/src/main/java/com/distributedshop/product/dto/ProductResponse.java
product-service/src/main/java/com/distributedshop/product/dto/UtcTimestamp.java
product-service/src/main/java/com/distributedshop/product/dto/UuidValue.java
product-service/src/main/java/com/distributedshop/product/entity/Product.java
product-service/src/main/java/com/distributedshop/product/exception/ApiException.java
product-service/src/main/java/com/distributedshop/product/exception/ApiExceptionHandler.java
product-service/src/main/java/com/distributedshop/product/repository/ProductRepository.java
product-service/src/main/java/com/distributedshop/product/security/BearerTokenFilter.java
product-service/src/main/java/com/distributedshop/product/security/CorrelationFilter.java
product-service/src/main/java/com/distributedshop/product/security/ErrorWriter.java
product-service/src/main/java/com/distributedshop/product/security/TokenRegistry.java
product-service/src/main/java/com/distributedshop/product/service/Money.java
product-service/src/main/java/com/distributedshop/product/service/ProductService.java
product-service/src/main/resources/application.yml
product-service/src/main/resources/db/migration/V1__create_products.sql
product-service/src/main/resources/db/migration/V2__seed_products.sql
product-service/src/test/java/com/distributedshop/product/ProductApiIntegrationTest.java
product-service/src/test/java/com/distributedshop/product/security/TokenRegistryTest.java
product-service/src/test/java/com/distributedshop/product/service/MoneyTest.java
product-service/src/test/java/com/distributedshop/product/service/ProductServiceTest.java
product-service/src/test/resources/application.yml
```
