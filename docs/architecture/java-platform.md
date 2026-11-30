# Bộ phiên bản Java dùng chung

Quyết định ngày 2026-11-30 cho Product Service và các service Java triển khai sau. Đây là lựa chọn nền tảng, không thay API Contract hoặc state machine.

| Thành phần | Phiên bản / quyết định |
| --- | --- |
| Java | 21 LTS, source/release 21 |
| Spring Boot | 4.1.3 stable, parent BOM quản lý Spring Framework/Data/Security, Jackson và Flyway |
| Spring Cloud dự kiến | BOM 2025.1.2 cho Gateway sau này; chưa đưa dependency Cloud vào Product |
| Spring Cloud Gateway dự kiến | Dòng 5.0.x do Cloud BOM 2025.1.2 quản lý; xác minh patch khi thực sự khởi tạo Gateway |
| Maven | 3.9.16, Wrapper 3.3.4 only-script; pin distribution SHA-256 |
| MySQL | Giữ image 8.4.13.1 từ nhiệm vụ hạ tầng |
| Testcontainers | 2.0.5, chỉ test, MySQL tmpfs cô lập; không dùng demo volume |

Boot 4.1.3 được chọn vì là bản stable đã có patch, hỗ trợ Java 21 và đã được Spring Cloud 2025.1.2 liệt kê tương thích; không mặc định chọn bản Boot mới nhất 4.2.0 khi chưa cần mở rộng thế hệ Cloud. Không chọn Boot 3.5 vì release train Cloud tương ứng đã được đánh dấu hết hỗ trợ OSS trong bảng nguồn hiện tại.

Apache còn hỗ trợ cả Maven 3.10.2 và 3.9.16; chọn 3.9.16 để giữ một dòng 3.9 ổn định cho các service. Distribution đã được đối chiếu SHA-512 từ Maven Central trước khi pin SHA-256 trong wrapper properties. Wrapper lấy từ Spring Initializr chính thức, không tự viết bộ tải Maven.

Boot 4 dùng starter webmvc/flyway tách module và Jackson 3. Không thêm Jackson 2 hoặc tự override Spring Framework/Hibernate/Flyway rời BOM. Product dùng MVC servlet; Gateway sau này có thể dùng reactive stack trong module riêng, không trộn hai web stack trong Product.

Nguồn kiểm chứng:

- [Spring Boot 4.1 system requirements](https://docs.spring.io/spring-boot/4.1/system-requirements.html): Java 17..27, Maven từ 3.6.3; Java 21 nằm trong miền hỗ trợ.
- [Spring Cloud compatibility](https://spring.io/projects/spring-cloud/): train 2025.1.x hỗ trợ Boot 4.1.x từ bản 2025.1.2.
- [Cloud supported versions và Gateway](https://github.com/spring-cloud/spring-cloud-release/wiki/Supported-Versions).
- [Maven release history](https://maven.apache.org/docs/history.html), [Maven Wrapper](https://maven.apache.org/tools/wrapper/).
- [Testcontainers MySQL](https://java.testcontainers.org/modules/databases/mysql/).

Trước khi đổi BOM hoặc dùng cho Gateway, kiểm tra lại tình trạng hỗ trợ và chạy regression; tính tương thích đã xác minh ở đây không thay thế kiểm thử Gateway thật. Chưa có Gateway, Inventory, Order, Payment hoặc RabbitMQ được khởi tạo.
