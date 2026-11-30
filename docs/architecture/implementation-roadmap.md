# Lộ trình phát triển cá nhân và tiêu chí nghiệm thu

## Cách sử dụng lộ trình

Distributed Shop do một người phát triển với sự hỗ trợ của Codex, phục vụ học Backend Java, hệ phân tán và xây dựng portfolio. Hiện chỉ có cấu trúc và thiết kế; chưa có code nghiệp vụ, ứng dụng, dependency, container hoặc pipeline đang chạy. Tài liệu này không tuyên bố các bước triển khai đã hoàn thành.

Thực hiện đúng thứ tự 12 bước bên dưới, mỗi lần tập trung một chức năng/phụ thuộc chính, kiểm thử rồi mới mở rộng. **Không ấn định số tuần**. Tiến độ dựa trên bằng chứng nghiệm thu và thời gian học, không dựa trên việc hoàn thành đồng loạt nhiều công nghệ.

Giữ Monorepo, bốn microservices nghiệp vụ Product/Inventory/Order/Payment và API Gateway. [Contract](../api-contracts/common-conventions.md), [10 trạng thái Order](order-lifecycle.md), [kiến trúc](system-architecture.md), [sequence diagram](../diagrams/order-flow.md), tiền VND nguyên, auth demo, idempotency, transaction cục bộ, tombstone, đối soát và giao dịch bù không thay đổi. Một người có thể sửa mọi module trong phạm vi nhiệm vụ, nhưng ứng dụng vẫn không được truy cập database của dịch vụ khác.

Sau mỗi chức năng, chạy Unit Test/Integration Test phù hợp, ghi lệnh/kết quả và phần chưa chạy. Test double chỉ dùng trong môi trường kiểm thử, ghi rõ khác biệt với tích hợp thật. Feature chưa hỗ trợ phải bị chặn trước khi nhận công việc, ví dụ 503 SERVICE_UNAVAILABLE theo gate demo; không tự đổi DECLINE/DELAYED sang APPROVE hoặc nhận hủy rồi bỏ qua. Không dùng mock thành công làm kết quả demo thực tế.

## Bước 1. Hoàn thiện thiết kế

**Công việc tuần tự:**

- Rà soát contract, trạng thái, schema dữ liệu, index/unique constraint, transaction, kiểu tiền, quyền truy cập và các race condition. Ghi quyết định kỹ thuật và câu hỏi còn mở.
- Xác minh Java 21, phiên bản Spring Boot/Spring Cloud/Maven/image ổn định và tương thích từ nguồn chính thức khi nhiệm vụ khởi tạo cho phép; chọn Maven layout, cách migration và quy ước cấu hình. Không tự thêm framework/nền tảng mới.
- Giữ các mặc định cấu hình được: reservation TTL 300 giây; connect timeout 1 giây; request timeout 3 giây; backoff 1/2/4 giây; reconciliation interval 5 giây; manual review threshold 900 giây.
- Xác định chiến lược Unit Test, Integration Test, contract test và cách ghi bằng chứng. Đọc [seed](../database/seed-data.md) trước khi thiết kế migration/seed.

**Tiêu chí đạt:** tài liệu nhất quán, phân biệt thiết kế với triển khai; biết rõ các quyết định phải chốt trước từng bước. Không coi việc hoàn thiện tài liệu là đã có hệ thống chạy được.

## Bước 2. Docker Compose, MySQL và dữ liệu mẫu

**Phụ thuộc:** bước 1 và nhiệm vụ triển khai môi trường được cho phép.

**Công việc tuần tự:**

- Bắt đầu với một MySQL instance, bốn database và tài khoản quyền tối thiểu riêng cho Product, Inventory, Order, Payment; healthcheck, volume và cấu hình port loopback khi cần debug.
- Tạo cấu hình Compose, file mẫu môi trường chỉ có placeholder và hướng dẫn khởi động/dừng/kiểm tra. Không khởi động RabbitMQ, Redis, Prometheus/Grafana hoặc cả bốn ứng dụng khi chưa tới bước tương ứng.
- Dùng bộ seed v1 gồm năm UUID cố định, tên/giá/tồn tại seed-data.md; Product và Inventory dùng chung productId. Chuẩn bị manifest/kiểm tra tính hợp lệ và kế hoạch reset môi trường thử riêng.
- Bước này dựng nền database; schema nghiệp vụ và thao tác nạp seed Product/Inventory thực hiện cùng migration của dịch vụ ở bước 3/4. Không tạo trước toàn bộ bảng nghiệp vụ trong infrastructure hoặc cho một ứng dụng ghi xuyên database để nạp seed.

**Tiêu chí đạt:** cấu hình Compose hợp lệ, MySQL healthy khi được chạy, đủ bốn database/user, mỗi tài khoản bị từ chối truy cập database khác. Seed manifest có đúng năm UUID duy nhất, tiền integer VND và sản phẩm tồn 10. Có hướng dẫn reset nhưng không reset dữ liệu đang dùng hoặc xóa nghĩa vụ chưa đối soát.

## Bước 3. Product Service

**Phụ thuộc:** MySQL nền và bộ phiên bản/migration đã chốt.

**Công việc tuần tự:**

- Khởi tạo riêng Product với Maven Wrapper khi được giao; migration/seed product_db theo năm UUID. Kiểm tra seed lặp không cộng thêm dữ liệu hoặc ghi đè dữ liệu đang chạy.
- Làm lần lượt list, detail và price-quotes; validation/error schema/auth theo contract. Chốt giá từ primary, không đưa Redis hoặc read replica vào lúc này.
- Test sau từng endpoint: sản phẩm thiếu/INACTIVE, quantity/dòng trùng, giá 0, giá biên/tràn, snapshot và tổng tiền. Token CUSTOMER chỉ đọc public API; token service:order mới gọi price-quotes.

**Tiêu chí đạt:** Unit Test và Integration Test với MySQL thật chứng minh quote toàn bộ hoặc lỗi toàn bộ, phép tính VND chính xác; seed/API nhất quán. Test có thể gọi trực tiếp service qua loopback trong môi trường kiểm thử có auth; chưa phải luồng client qua Gateway hoàn chỉnh.

## Bước 4. Inventory Service

**Phụ thuộc:** Product đã ổn định và danh sách productId cố định.

**Công việc tuần tự:**

- Migration inventory_db và seed cùng năm productId; không đọc database Product. Làm availability và query, rồi reserve batch nguyên tử.
- Thêm confirm, release theo order với tombstone, return toàn phần, TTL/expire và idempotency. Kiểm tra deadline trong transaction/action/query ngay từ lúc có reserve, không để tới bước Recovery mới bảo vệ hết hạn.
- Ràng buộc unique orderId, thứ tự khóa theo productId hoặc conditional update/version; giữ available = onHand - reserved >= 0. Endpoint chỉ cho service:order có quyền.
- Test reserve/confirm/release/return trùng, rollback batch, deadline, request đến sau tombstone. Có thể dùng 100 yêu cầu reserve độc lập trên stock 10 để kiểm tra Inventory riêng; không gọi đó là 100 đơn end-to-end.

**Tiêu chí đạt:** MySQL Integration Test/concurrency test cho tối đa 10 reservation thành công trên stock 10, không âm hoặc giữ một phần; confirm/expire chỉ một bên thắng; return không cộng lại nhiều lần. Không cần Order/Payment thật để chứng minh bất biến cục bộ.

## Bước 5. Order Service

**Phụ thuộc:** Product/Inventory thật có API đã nghiệm thu; Payment chưa triển khai.

**Công việc tuần tự:**

- Migration order_db; snapshot giá server, tạo/xem/danh sách đơn, idempotency theo principal, tiến độ/công việc và version/CAS lưu bền. Khai báo đủ 10 trạng thái giữ nguyên từ contract.
- Làm từng bước REST tới Product/Inventory, trường hợp REJECTED thiếu hàng; lưu ý định trước HTTP, không giữ khóa database khi chờ mạng.
- Xây payment-context/payment-results, inbox callback, bước chờ Payment, điều kiện nhận hủy, ý định bù và khóa giữa hủy/CONFIRMING theo contract.
- Viết test double đúng contract Payment trong test, kiểm tra các nhánh thành công/thất bại/không rõ kết quả. Ghi rõ chưa có bằng chứng charge/refund thật của dịch vụ mô phỏng.
- Có bảo vệ tối thiểu ngay từ đầu: lỗi/timeout không kết thúc sai, key và ý định không mất sau restart, không bỏ tombstone/bù. Không bật demo tạo đơn có tác động tới Payment chưa sẵn sàng; giữ gate trước khi nhận công việc tương ứng.

**Tiêu chí đạt:** Unit Test cho state transition/điều kiện cuối, Integration Test order_db và tích hợp Product/Inventory; test Payment còn được ghi là stub. Chưa tuyên bố Order/Payment end-to-end hoàn tất, không lấy kết quả stub để gán CONFIRMED trong môi trường demo thực.

## Bước 6. Payment Service

**Phụ thuộc:** Order có payment-context, callback và tiến độ bền; Product/Inventory ổn định.

**Công việc tuần tự:**

- Migration payment_db, một payment/order, ledger mô phỏng, idempotency, query và xác minh amount/currency/reservation từ Order; không tích hợp cổng thanh toán thật.
- Làm APPROVE rồi DECLINE, callback bền/inbox phía Order, closure theo order và refund toàn phần. Worker bắt đầu và closure dùng cùng khóa/CAS; tạo tombstone khi charge chưa đến.
- Tích hợp Order với Payment thật; lần lượt nghiệm thu thành công, thiếu hàng, thất bại, hủy, release/return/refund và các race request đến muộn.
- Thêm retry/reconciliation, UNKNOWN resolver và mốc manual review tối thiểu để không giả định timeout là FAILED; DELAYED scenario chỉ mở khi resolver và bù đã sẵn sàng. Bước 9 sẽ thử lỗi và củng cố recovery toàn diện.

**Tiêu chí đạt:** 500000 VND cho Bàn phím quantity 2 được xác minh server; một debit/order và tối đa một full refund. CANCELLED chỉ sau khi tiền và tồn sạch; CONFIRMED chỉ sau payment SUCCEEDED và inventory CONFIRMED. GET 404 không thay closure/release; callback cũ không đảo trạng thái. Có Integration Test REST giữa bốn service thật, tách khỏi test dùng stub.

## Bước 7. API Gateway và Frontend

**Phụ thuộc:** các luồng REST bốn service ở bước 6 đã có bằng chứng.

**Công việc tuần tự:**

- Tạo Gateway với route allowlist public Order/Product, auth token và correlation ID; chặn internal API, không định tuyến trực tiếp Payment/Inventory cho client.
- Frontend dùng HTML, CSS, JavaScript thuần: nhập token demo giữ trong bộ nhớ, catalog, tạo đơn, xem/poll trạng thái và yêu cầu hủy. Không tự chốt giá, gọi nội bộ hoặc nhúng secret.
- Test quyền hai customer, header giả danh, CORS, idempotency qua Gateway, snapshot tiền và từng trạng thái xử lý hiển thị đúng. Chạy lại các luồng thành công/thiếu hàng/thất bại/hủy qua đường client thật.

**Tiêu chí đạt:** baseline REST end-to-end qua Gateway, chỉ có endpoint public được phép; token được dịch vụ đích xác minh lại. Kịch bản 100 đơn độc lập stock 10 đạt 10 CONFIRMED/90 REJECTED trong điều kiện APPROVE không lỗi trước TTL theo seed; test trùng cùng key chỉ tạo một đơn. Không tuyên bố messaging, HA hoặc scaling đã xong.

## Bước 8. RabbitMQ và Saga

**Phụ thuộc:** baseline REST ổn định, state machine và giao dịch bù đã hoạt động.

**Công việc tuần tự:**

- Bổ sung riêng RabbitMQ và thử kết nối/queue trên một môi trường demo trước; sau đó chốt command/event envelope, binding, kết quả các command bù và DLQ.
- Chuyển từng action sang Saga Orchestration do Order điều phối. Giữ nguyên business key, state, tombstone, bù và query REST có thẩm quyền; chọn một transport cho action/order, không dual-run REST/broker.
- **Triển khai Outbox/Inbox tối thiểu trước khi bật luồng message nghiệp vụ.** Ghi outbox cùng transaction nghiệp vụ, xử lý inbox cùng transaction cục bộ, ack sau commit, publisher confirms, retry/DLQ. Đây là phụ thuộc tính đúng đắn đã có trong thiết kế, không phải thêm công nghệ ngoài lộ trình.
- Chuyển chế độ demo khi đã dừng nhận việc và xác minh không còn nghĩa vụ cũ chưa xong; không xóa dữ liệu để giả lập migration. Migration order đang chạy cần thiết kế riêng.
- Test relay publish trùng, consumer nhận lại, mất broker và restart quanh commit/publish/ack. Không tuyên bố exactly-once.

**Tiêu chí đạt:** Integration Test RabbitMQ/MySQL và luồng Saga chứng minh không mất ý định sau commit, duplicate không tạo thêm charge/stock mutation. Bước 11 mang nhãn Outbox nâng cao để tối ưu/hoàn thiện relay, không được dùng làm lý do trì hoãn Outbox/Inbox bắt buộc khi bật messaging. Nếu phần tối thiểu chưa sẵn sàng, giữ REST làm luồng chính và chỉ thử broker cô lập.

## Bước 9. Fault Tolerance và Recovery

**Phụ thuộc:** REST/Saga có tiến độ bền, query, tombstone, bù và cơ chế chống trùng. Các guard tối thiểu đã có ở bước 4..8.

**Công việc tuần tự:**

- Thử lỗi có hệ thống: timeout trước/sau commit, mất response, restart worker/dịch vụ, broker outage, callback/event trùng/cũ/đảo thứ tự.
- Củng cố retry một tầng, backoff 1/2/4 giây, request deadline tổng 3 giây gồm connect tối đa 1 giây, đối soát mỗi 5 giây và MANUAL_REVIEW sau 900 giây. Mốc chưa giải quyết không bị reset khi retry/lease/restart.
- Thử DELAYED_APPROVE 360 giây vượt TTL 300: expire nhả hàng, thành công đến muộn phải refund; confirm timeout giữ CONFIRMING để đối soát, không refund song song khi chưa biết đã xuất kho chưa.
- Làm runbook/công cụ phục hồi có audit, resume đúng bước; callback trong manual review chỉ bổ sung bằng chứng, không tự thoát trạng thái hay tạo mutation mới.

**Tiêu chí đạt:** replay/crash không gây debit/credit/stock mutation lần hai; không CANCELLED khi tiền còn UNKNOWN/SUCCEEDED chưa hoàn hoặc hàng đã xuất chưa return. Có bằng chứng thời gian phục hồi và giới hạn thật, không gọi threshold 15 phút là bằng chứng tài chính thất bại. Phần chưa phục hồi phải được giữ rõ để can thiệp, không reset che lỗi.

## Bước 10. Load Balancing, Scaling và Monitoring

**Phụ thuộc:** đúng đắn và recovery đã được kiểm thử trên một instance.

**Công việc tuần tự:**

- Thêm metrics và log có correlation ID, rồi Prometheus và Grafana; tránh label orderId/userId có cardinality cao, không log credential.
- Thử tăng replica từng dịch vụ, cấu hình chọn instance/load balancing và port nội bộ; giữ cùng principal, constraint, version/lease và endpoint permission.
- Dùng JMeter đo một instance so với nhiều instance trên dữ liệu/cấu hình/tài nguyên mô tả rõ, không thay đồng thời nhiều yếu tố.
- Theo dõi throughput, p95/p99, error rate, backlog, nghĩa vụ chưa giải quyết và stock/ledger cuối. Scaling không được làm mất bất biến.

**Tiêu chí đạt:** có dashboard và kết quả đo tái lập được; route public không mở thêm internal API. Không mặc định nhiều replica nhanh hơn, không gọi Compose một host là HA nhiều máy. Tách benchmark không lỗi khỏi fault test và kiểm thử tranh stock.

## Bước 11. Các tính năng nâng cao: Outbox, Redis, Replication, Distributed Tracing, Auto Scaling

**Phụ thuộc:** hệ thống đúng và có baseline quan sát/hiệu năng. Làm từng hạng mục, nghiệm thu riêng rồi mới chuyển hạng mục tiếp theo.

| Hạng mục | Phạm vi học và triển khai | Bằng chứng |
| --- | --- | --- |
| Outbox nâng cao | Hoàn thiện relay từ bước 8: batching/claim, retry, backlog, audit và retention an toàn | Không purge ý định chưa publish/chưa giải quyết; nhiều relay không làm mất lệnh |
| Redis | Cache catalog với TTL/invalidation và fallback có kiểm soát | Cache lỗi không đổi giá chốt hoặc quyết định tồn kho, không gây quá tải database khi fallback |
| Replication | Product read replica và hướng Redis replication/failover có kiểm thử | Quote/tồn/payment/đối soát không đọc dữ liệu trễ; không gọi replication là failover khi chưa thử promotion/endpoint |
| Distributed Tracing | Mở rộng từ correlation ID để quan sát REST/message và bước bù | Truy vết được luồng và lỗi, không lộ secret; công cụ/thư viện sẽ chọn bằng nhiệm vụ riêng |
| Auto Scaling | Thiết kế/thử chính sách dựa trên metrics và giới hạn tài nguyên | Đo scale-out/scale-in, xử lý công việc đang chạy; chưa mặc định Compose tự cung cấp chức năng này |

Không tự đưa nền tảng tracing, orchestrator hoặc cloud mới vào repository. Cần chốt phạm vi/công cụ tương thích trước khi làm từng thử nghiệm; có thể ghi rõ hạng mục mới ở mức thiết kế/thử nghiệm. Hạ tầng quorum/failure domain, backup/restore và điểm lỗi đơn phải được mô tả trung thực. Không dùng hạng mục nâng cao để trì hoãn idempotency, đối soát, bù hoặc atomic handoff bắt buộc từ các bước trước.

## Bước 12. Kiểm thử và báo cáo

**Phụ thuộc:** các tính năng thực tế đã triển khai, danh sách phần còn thiếu và môi trường chạy tái lập được. Đây là bước tổng hợp, không phải lúc bắt đầu viết test.

- Hoàn thiện Unit Test cho tính tiền/validation, trạng thái và điều kiện kết thúc; Integration Test với MySQL/RabbitMQ/Redis theo phạm vi đã có, transaction/constraint/migration/auth và tương thích REST/event. Không dùng test chỉ lặp implementation để thay bằng chứng bất biến.
- Chạy regression toàn bộ thành công, thiếu hàng, thất bại, hủy, timeout, hết hạn, trùng/đến muộn, restart và phục hồi. Tổng hợp concurrency/scaling/fault-tolerance cùng cấu hình và giới hạn.
- Hoàn thiện CI/CD: build bằng Maven Wrapper, chạy Unit Test/Integration Test bắt buộc, lưu report/artifact, kiểm soát secret, không phát hành khi check thất bại; đường phát hành/deploy demo và rollback phải mô tả rõ. Nền tảng CI/CD được chọn riêng, hiện chưa có pipeline hoặc triển khai ngoài workspace.
- Hoàn thiện portfolio: README chạy từ môi trường sạch, sơ đồ/contract khớp code, hướng dẫn demo/reset, quyết định và tradeoff, số liệu có bằng chứng, lỗi đã gặp và cách phục hồi, phạm vi Codex hỗ trợ và giới hạn hiện tại.
- Không nhúng token vào tài liệu, script kiểm thử, dashboard hoặc screenshot. Các số đo/bằng chứng phải tái lập; không tạo kết quả kiểm thử hoặc mô tả tính năng chưa làm.

**Tiêu chí đạt:** bộ test bắt buộc xanh, CI/CD kiểm chứng được ở nền tảng đã chọn, có artifact/báo cáo demo phù hợp; mỗi tính năng có trạng thái hoàn thành/thiết kế/chưa triển khai rõ. Chỉ công bố đủ contract REST/messaging hoặc nâng cao khi có bằng chứng tương ứng.

## Ma trận kiểm thử bắt buộc xuyên lộ trình

Đây là checklist thiết kế và lịch kiểm chứng, **chưa phải kết quả test runtime**. Giữ toàn bộ cơ chế đúng đắn từ kế hoạch trước; kiểm thử đơn vị/cục bộ sớm, tích hợp thật khi dịch vụ phụ thuộc sẵn sàng và regression ở bước 12.

| Tình huống | Cơ chế giữ nguyên | Kiểm chứng đầu tiên và mở rộng |
| --- | --- | --- |
| Tạo order trùng, key dùng lại cho body khác | Auth trước replay, hash payload, một order/key | Bước 5; qua Gateway ở 7, regression 12 |
| Hai request tranh lượng hàng cuối | Transaction batch, khóa/version/conditional update, unique orderId | Inventory ở 4; 100 đơn thật ở 7 và scaling 10 |
| Reserve tới sau release | Release tombstone theo order, GET 404 không đủ | Inventory ở 4; tích hợp bù ở 6, fault 9 |
| Charge tới sau closure | Kiểm tra lại business key sau context, tombstone chặn tạo | Payment ở 6; chặn mạng/commit ở 9 |
| Worker bắt đầu cạnh tranh closure | Cùng khóa/CAS đánh dấu bắt đầu và kiểm tra closure | Bước 6 và 9, cả hai thứ tự thắng |
| Hủy cạnh tranh PaymentSucceeded | CAS chọn COMPENSATING hoặc CONFIRMING | Test double ở 5, thật ở 6 và fault 9 |
| Replay ACTIVE/CONFIRMED/SUCCEEDED cũ | Query current trước khi kết luận trạng thái cuối | Cục bộ ở 4/6, xuyên dịch vụ ở 9 |
| Confirm/expire tại deadline | now < expiresAt dưới cùng khóa Inventory | Bước 4 và fault 9 |
| Timeout confirm | Giữ CONFIRMING, query trước khi bù | Test ở 5/6, fault 9 |
| Timeout payment, GET 404 khi POST đang bay | UNKNOWN, retry cùng key hoặc closure | Bước 6 và fault 9 |
| Charge thành công sau expiry/hủy | Closure, query, refund một lần, không xuất kho lại | Bước 6 và fault 9 |
| Callback/event trùng/cũ/đảo thứ tự | Inbox, eventId/hash, query authoritative, CAS đúng state | REST ở 5/6, broker ở 8 và fault 9 |
| Retry/đối soát/restart cạnh tranh | Lease/version, một retry owner, deadline lưu bền | Cục bộ ở 5/6, stress/fault 9 và replica 10 |
| Refund/return commit nhưng mất response | Query/replay và unique operation tránh cộng hai lần | Cục bộ ở 4/6, fault 9 |
| MANUAL_REVIEW có bằng chứng mới | Lưu quan sát, resume đúng bước có audit | Bước 6 và runbook/fault 9 |
| Reset còn request/job/message cũ | Dừng toàn run và dọn đúng phạm vi, không purge trong vận hành thường | Chuẩn bị ở 2, kiểm tra lại sau mỗi công nghệ mới và bước 12 |

## Các phụ thuộc và quyết định còn cần giải quyết

- **Order trước Payment:** bước 5 chỉ có test double Payment và không công bố kết quả end-to-end; bước 6 tích hợp thật, bước 7 mới có đường client qua Gateway. Không đổi contract để né thứ tự này.
- **Seed trước schema nghiệp vụ:** bước 2 chuẩn bị MySQL, bộ seed và quy trình; nạp Product/Inventory theo migration riêng ở bước 3/4. Không chia sẻ bảng hoặc viết xuyên database.
- **RabbitMQ trước mục Outbox nâng cao:** atomic outbox/inbox tối thiểu phải có khi bật xử lý nghiệp vụ ở bước 8; bước 11 hoàn thiện/tối ưu. Nếu trì hoãn phần tối thiểu thì broker chỉ được thử cô lập, chưa thay REST làm luồng chính.
- **Recovery nằm sau messaging:** bước 9 là kiểm thử và củng cố toàn diện; deadline, idempotency, tombstone, retry/đối soát tối thiểu và bù vẫn bắt buộc từ bước 4..8. Không lấy số thứ tự làm lý do trả trạng thái cuối sai.
- Trước bước lập trình đầu tiên: chốt MySQL image được hỗ trợ, Maven layout/migration/schema và phiên bản Java framework tương thích khi khởi tạo ứng dụng. Các bảng/index/lease và mapping cấu hình phải cụ thể hóa theo service.
- Trước bước 8: chốt route/binding/DLQ và schema kết quả command bù; trước bước 9: runbook/audit; trước bước 10: cơ chế chọn instance và mục tiêu đo theo máy demo; trước bước 11: công cụ và giới hạn cho từng thử nghiệm nâng cao.
- Cách phục vụ frontend tĩnh port 3000 và nền tảng CI/CD chưa được chọn; không cần thêm frontend framework hoặc Auth Service. Giới hạn auth demo vẫn như common conventions.

## Nhiệm vụ triển khai đầu tiên được đề xuất

Sau khi chốt các quyết định nền của bước 1, thực hiện một nhiệm vụ nhỏ thuộc bước 2: **tạo Docker Compose chỉ cho MySQL**, bốn database/user, cấu hình môi trường mẫu không có secret thật, healthcheck, volume và hướng dẫn kiểm tra/reset an toàn. Đối chiếu seed manifest năm sản phẩm, chưa nạp bảng nghiệp vụ trước migration Product/Inventory.

Nghiệm thu cấu hình, quyền tách database và trạng thái MySQL khi được cho phép chạy môi trường; ghi rõ phần chưa chạy. Chưa tạo Spring Boot, RabbitMQ/Redis/monitoring hoặc logic nghiệp vụ trong nhiệm vụ nền này. Đây là đề xuất cho nhiệm vụ tiếp theo, không phải việc đã thực hiện khi cập nhật kế hoạch.
