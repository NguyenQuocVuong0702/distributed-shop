# Hạ tầng MySQL cho Distributed Shop

Phạm vi hiện tại chỉ có MySQL, bốn database và tài khoản tách biệt. Chưa có bảng nghiệp vụ, migration ứng dụng hoặc seed sản phẩm. Không triển khai RabbitMQ, Redis, Monitoring hoặc Spring Boot trong bước này. Danh sách sản phẩm tại [seed-data.md](../../docs/database/seed-data.md) chỉ là đặc tả cho migration của Product/Inventory sau này.

## Phiên bản và cấu hình

Image được pin **`mysql:8.4.13.1`**, thuộc dòng 8.4 LTS, đã đối chiếu ngày 2026-11-30 với [release notes MySQL](https://dev.mysql.com/doc/relnotes/mysql/8.4/en/news-8-4-13-1.html), [Docker Official Image](https://hub.docker.com/_/mysql) và manifest registry. Không dùng tag trôi `latest`, `8` hoặc `8.4`. Khi nâng phiên bản cần kiểm tra release notes, backup và kế hoạch nâng cấp riêng; không đổi tag rồi xóa volume để né migration.

Image tag patch này trả `SELECT VERSION()` là `8.4.13` trong lần kiểm tra thực tế; lưu cả tag/digest image và server version để phân biệt phiên bản gói image với chuỗi version của server.

| Thành phần | Giá trị |
| --- | --- |
| Compose project | `distributed-shop` |
| Service / DNS nội bộ | `mysql`, port `3306` |
| Host endpoint mặc định | `127.0.0.1:3306` |
| Named volume | `distributed-shop_mysql_data` tại `/var/lib/mysql` |
| Network riêng | `distributed-shop_backend`, bridge theo project |
| Charset / collation | `utf8mb4` / `utf8mb4_0900_ai_ci` |
| Timezone container / MySQL | UTC / `+00:00` |
| Giới hạn mặc định | 1 CPU, 1 GiB RAM, 256 PIDs |
| InnoDB buffer pool / kết nối | 128 MiB / tối đa 100 kết nối |
| Restart / dừng mềm | `unless-stopped` / 60 giây |

Không đặt container_name cố định; Compose sinh tên theo project/service. Network riêng không thay thế xác thực hoặc bảo vệ credential. Chỉ publish TCP 3306 trên IPv4 loopback, không publish MySQL X Protocol. Root chỉ được đăng nhập nội bộ qua localhost, không dùng cho ứng dụng.

## Chuẩn bị môi trường

Chạy các lệnh từ gốc workspace, với Docker Desktop ở chế độ Linux containers và Engine đang chạy. Kiểm tra port trước khi khởi động:

```powershell
docker version
docker compose version
Get-NetTCPConnection -LocalPort 3306 -State Listen -ErrorAction SilentlyContinue
```

Nếu port đang dùng, giữ nguyên tiến trình/container đó và đổi MYSQL_PORT trong `.env`, ví dụ 3307. Không dừng hoặc xóa container/volume của dự án khác. Trước khi dùng lại tài nguyên có sẵn, kiểm tra label Compose project và đường dẫn workspace; không chiếm volume có dữ liệu mà không xác minh nguồn gốc.

Tạo `.env` cục bộ với năm mật khẩu ngẫu nhiên độc lập, mỗi mật khẩu 32 byte sinh bằng CSPRNG rồi mã hóa hex; script không in giá trị và dùng CreateNew để tránh ghi đè:

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\infrastructure\mysql\Initialize-LocalEnv.ps1
git check-ignore .env
```

ExecutionPolicy trên đây chỉ áp dụng cho tiến trình PowerShell chạy script, không thay đổi policy máy. Nếu `.env` đã tồn tại, script giữ nguyên. Có thể điền thủ công theo [.env.example](../../.env.example); password phải có 32..128 ký tự trong A-Z, a-z, 0-9, `_`, `-`, riêng biệt cho từng tài khoản. Quy ước này tránh nội suy/escape SQL và Compose; script init từ chối giá trị sai mà không log giá trị. File mẫu để trống password nên không thể khởi động khi chưa cấu hình.

| Biến môi trường | Mặc định / ý nghĩa |
| --- | --- |
| `MYSQL_PORT` | 3306, host port; container vẫn dùng 3306 |
| `MYSQL_CPUS` | 1.0, giới hạn CPU |
| `MYSQL_MEMORY_LIMIT` | 1g, giới hạn RAM theo cú pháp Docker |
| `MYSQL_ROOT_PASSWORD` | Bắt buộc; chỉ phục vụ quản trị/khởi tạo trong container |
| `ORDER_DB_PASSWORD` | Bắt buộc, credential order_user |
| `PRODUCT_DB_PASSWORD` | Bắt buộc, credential product_user |
| `INVENTORY_DB_PASSWORD` | Bắt buộc, credential inventory_user |
| `PAYMENT_DB_PASSWORD` | Bắt buộc, credential payment_user |

`.env` được Git bỏ qua; không dán nội dung file, `docker inspect` toàn bộ hoặc output `docker compose config` đã expand vào báo cáo. Dùng `config --quiet` để validate mà không in secret. Biến môi trường của shell có thể ưu tiên hơn `.env`; tránh để credential cũ trong shell làm lệch cấu hình. Credential qua environment vẫn có thể được người có quyền quản trị Docker đọc; đây là cấu hình local development, không phải secret store production.

## Khởi động, dừng và kiểm tra

```powershell
docker compose --project-name distributed-shop config --quiet
docker compose --project-name distributed-shop pull mysql
docker compose --project-name distributed-shop up -d --wait --wait-timeout 180 mysql
docker compose --project-name distributed-shop ps
```

Healthcheck dùng product_user qua TCP để chạy SELECT 1 trong product_db, kiểm tra cả xác thực và truy vấn. Temporary server khi init không mở TCP nên không bị coi là ready quá sớm. Kiểm tra mỗi 5 giây, timeout 3 giây, start period 30 giây và 30 lần retry; readiness không thay kiểm tra schema ứng dụng trong tương lai.

```powershell
docker compose --project-name distributed-shop stop mysql
docker compose --project-name distributed-shop start mysql
docker compose --project-name distributed-shop restart mysql
docker stats --no-stream (docker compose --project-name distributed-shop ps -q mysql)
```

`stop`/`restart` không xóa volume. `docker compose --project-name distributed-shop down` chỉ dọn container/network của project, vẫn giữ named volume nếu không dùng cờ volumes. Không dùng prune hoặc remove-orphans để dọn tài nguyên không thuộc nhiệm vụ.

## Khởi tạo lần đầu và phân quyền

[01-create-databases.sh](init/01-create-databases.sh) được [official entrypoint](https://github.com/docker-library/mysql/blob/master/docker-entrypoint.sh) xử lý trong `/docker-entrypoint-initdb.d` chỉ khi data directory chưa có database MySQL. Shell script nhận password từ environment; SQL không có secret cố định. `.sql` thuần không tự nội suy biến môi trường, vì vậy không đặt placeholder password vào SQL tĩnh.

| Database | Application account | Quyền |
| --- | --- | --- |
| `order_db` | `order_user` | ALL PRIVILEGES chỉ trên order_db, không GRANT OPTION |
| `product_db` | `product_user` | ALL PRIVILEGES chỉ trên product_db, không GRANT OPTION |
| `inventory_db` | `inventory_user` | ALL PRIVILEGES chỉ trên inventory_db, không GRANT OPTION |
| `payment_db` | `payment_user` | ALL PRIVILEGES chỉ trên payment_db, không GRANT OPTION |

Quyền schema gồm DDL cho migration cục bộ sau này; không có quyền quản trị toàn cục/FILE/CREATE USER. Dấu `_` trong database-level GRANT được escape để không thành wildcard sang tên database khác. Account ứng dụng dùng host `%` để kết nối từ container dịch vụ tương lai trong network; quyền dữ liệu vẫn chỉ trên database tương ứng. Metadata hệ thống mà MySQL cho phép đọc không đồng nghĩa có quyền truy cập dữ liệu dịch vụ khác.

Script không tạo bảng, dữ liệu sản phẩm hoặc khóa ngoại xuyên database. Không dùng root trong JDBC/application config. Khi có migration ở bước Product/Inventory, từng service chỉ áp migration/seed vào database của mình.

Thay `.env` hoặc script init **không** đổi password/user của volume đã khởi tạo. Muốn rotate credential phải thực hiện ALTER USER bằng quyền quản trị và đồng bộ `.env` có kiểm soát, không rerun init mù. Nếu init thất bại giữa chừng, giữ volume, xem lỗi cục bộ và lập kế hoạch sửa; không tự xóa volume. Các shell script cần LF; [.gitattributes](.gitattributes) giữ quy ước này khi checkout trên Windows.

## Kết nối database

Từ host: địa chỉ 127.0.0.1, port MYSQL_PORT trong `.env`, đúng database/user tương ứng; lấy password riêng từ `.env` cục bộ, không đưa vào command line hoặc commit. Ví dụ client có sẵn trên host sẽ hỏi password:

```powershell
mysql --protocol=TCP --host=127.0.0.1 --port=3306 --user=order_user --password order_db
```

Không cần cài mysql client lên host để kiểm tra; dùng client trong container và nhập password tại prompt:

```powershell
docker compose --project-name distributed-shop exec mysql mysql --protocol=TCP --host=127.0.0.1 --user=order_user --password order_db
```

Ứng dụng chạy trong cùng network sẽ dùng `mysql:3306`, không dùng localhost của container ứng dụng. Spring Boot/JDBC chưa được khởi tạo trong nhiệm vụ này.

## Kiểm thử hạ tầng có thể chạy lại

```powershell
powershell.exe -NoProfile -ExecutionPolicy Bypass -File .\infrastructure\mysql\Verify-MySql.ps1 -Restart
```

[Verify-MySql.ps1](Verify-MySql.ps1) chỉ chọn project `distributed-shop` bằng đường dẫn Compose/.env trong workspace, gọi [verify.sh](verify.sh), không in password. Khi có `-Restart`, nó chủ động restart **chỉ MySQL của project này**, vì vậy chạy khi không có tác vụ ứng dụng cần tránh gián đoạn.

Kiểm tra bốn database/charset/UTC, root local và quyền toàn cục; đăng nhập bốn tài khoản; 12 lần truy cập chéo phải nhận lỗi 1044. Mỗi tài khoản tạo một bảng probe tên duy nhất `__infra_probe_<UUID>` trong database của mình, ghi ký tự 4 byte utf8mb4, commit và xác minh lại sau restart. Probe dùng InnoDB, không phải TEMPORARY TABLE vì bảng tạm theo session không tồn tại qua restart.

Khối finally chỉ drop đúng bốn bảng probe của lần chạy, không chạm bảng khác; sau đó in trạng thái và docker stats. Không có `-Restart` thì bỏ qua phần kiểm tra persistence/restart, không được báo phần đó đã đạt. Nếu Docker mất kết nối khiến cleanup không chạy, script báo tên probe để người vận hành kiểm tra và dọn đúng bảng sau khi phục hồi; không xóa volume để cleanup.

## Kết quả kiểm tra Nhiệm vụ 04

Quan sát ngày 2026-11-30, các mẫu stats lúc 11:51:17–11:51:21 UTC+07:00. Đây là bằng chứng của lần chạy này, không thay thế việc kiểm tra health sau các thay đổi tiếp theo.

| Kiểm tra | Kết quả thực tế |
| --- | --- |
| Docker Engine / Compose | 29.9.3 / v5.7.0, Linux containers |
| Container | distributed-shop-mysql-1, running / healthy, 127.0.0.1:3306 |
| Image / server VERSION() | mysql:8.4.13.1 / 8.4.13 |
| Database | Đủ 4 database, utf8mb4_0900_ai_ci, UTC +00:00 |
| Tài khoản và quyền | 4/4 đăng nhập được, 12/12 truy cập database dịch vụ khác bị lỗi 1044; không có quyền global quản trị |
| Persistence | 4/4 bảng probe InnoDB giữ nguyên dữ liệu 4 byte utf8mb4 sau restart |
| Cleanup | Đã xóa đúng bảng probe; tổng số bảng trong bốn database sau kiểm thử bằng 0 |
| CPU ba mẫu | 0.50%, 0.56%, 4.83% |
| RAM ba mẫu | 438 MiB, 437.9 MiB, 438.7 MiB trên giới hạn 1 GiB |
| An toàn cấu hình | .env ignored/untracked; helper chạy lại giữ nguyên file; không có secret trong file bàn giao |

Repo digest đã pull: `mysql@sha256:8c233bad33d520a7aae1c1e619c3a9775f4a1ba2d463d692fada04ec7f40be00`. CPU/RAM là snapshot sau kiểm thử, không phải benchmark hoặc cam kết hiệu năng.

Lỗi đã xử lý: sandbox ban đầu không truy cập được Docker config/pipe nên kiểm tra và chạy Docker bằng quyền phù hợp; Windows PowerShell thêm CRLF ở cuối stdin khiến Bash gặp ký tự CR, test runner đã chuẩn hóa transport bằng tr trước khi chạy lại toàn bộ kiểm thử. Không sửa policy máy, không xóa volume hoặc dữ liệu có sẵn, không dừng/xóa container dự án khác.

## Reset và cảnh báo mất dữ liệu

Chưa thực hiện reset/xóa volume trong nhiệm vụ này. **Xóa volume sẽ mất vĩnh viễn cả bốn database, user và toàn bộ dữ liệu chưa backup.** Chỉ reset môi trường demo riêng sau khi được xác nhận, đã backup cần thiết, dừng client/dịch vụ/job và bảo đảm không còn request cũ theo seed-data.md.

Sau khi có xác nhận riêng, người vận hành có thể dừng project, kiểm tra label và xóa đúng named volume của dự án rồi khởi tạo lại:

```powershell
# Các lệnh dưới đây phá hủy dữ liệu; không chạy như một bước khởi động thường ngày.
docker compose --project-name distributed-shop down
docker volume inspect distributed-shop_mysql_data --format '{{json .Labels}}'
# Chỉ sau khi đã xác minh project, backup và xác nhận xóa dữ liệu:
docker volume rm distributed-shop_mysql_data
docker compose --project-name distributed-shop up -d --wait --wait-timeout 180 mysql
```

Không dùng `docker volume prune`, không xóa volume của dự án khác, không coi reset là bằng chứng hệ thống phục hồi đúng. MySQL named volume lưu trong Docker Engine/Docker Desktop; `git clean` hay clone repository không phải backup dữ liệu.
