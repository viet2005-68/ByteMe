# ADR-04 — Auth, độ sẵn sàng và bảo mật (Người 4, mũi A, B)

Nhánh: `phase2/auth-resilience`. Kết quả thô: `kaggle/results/phase2-auth-resilience/`, `zap/phase2-*`.

## Mục tiêu

1. Bão login không kéo chậm các endpoint khác: chạy login song song với browse mà browse vẫn giữ P95 < 500 ms.
2. Hệ thống quá tải thì trả lỗi nhanh (503 + `Retry-After`) thay vì treo request.
3. Đóng SEC-01, SEC-02, SEC-05 trong `docs/security-report.md`; ZAP không còn cảnh báo Medium.

## Nguyên nhân (đọc từ code pha 1)

| Mã | Vấn đề | Dẫn chứng |
| --- | --- | --- |
| A | Không gì giới hạn số phép băm BCrypt chạy cùng lúc. BCrypt cost 10 tốn khoảng 50–100 ms CPU mỗi lần; Tomcat chạy virtual thread nên không có thread pool nào chặn trước. 100 login đồng thời = 100 phép băm tranh 4 vCPU với MySQL và luồng đọc thực đơn. | `platform/security/BCryptPasswordHasher.java`, `spring.threads.virtual.enabled=true` |
| B | `LoginRateLimiter.take()` là `synchronized` trên một `HashMap` dùng chung: mọi request login (cả ở filter IP lẫn ở controller theo email) xếp hàng qua một khóa. Lượt dọn bucket hết hạn quét toàn map trong khóa đó. | `platform/security/LoginRateLimiter.java` |
| — | Không có timeout nào được cấu hình: Hikari chờ kết nối 30 s (mặc định), transaction không giới hạn, Tomcat không giới hạn hàng đợi. Pool cạn thì request treo 30 s rồi nhận 500. | `application.yml` |
| SEC-01 | springdoc 2.8.17 kéo `org.webjars:swagger-ui` 5.32.2, trong bundle có DOMPurify 3.3.2 (ZAP 10003, Medium). | `pom.xml` |
| SEC-02 | Swagger UI không có header CSP (ZAP 10038, Medium) và được bật ở mọi môi trường. | `config/SecurityConfiguration.java` |
| SEC-05 | `GET /error` gọi thẳng trả HTTP 500 với `status: 999, error: "None"` của `BasicErrorController` (ZAP 90022, Low). | Spring Boot mặc định |

## Giải pháp

### B — Rate limiter không khóa toàn cục

`LoginRateLimiter` chuyển sang `ConcurrentHashMap.compute`: mỗi key (email hoặc IP) được cập nhật nguyên tử trong ô của chính nó, hai key khác nhau không chặn nhau. Dọn rác do một luồng duy nhất thắng CAS trên `nextCleanup` thực hiện, các luồng khác đi tiếp; `removeIf` của `ConcurrentHashMap` xóa có điều kiện theo giá trị nên không xóa nhầm bucket vừa được làm mới. Hành vi quota giữ nguyên (cửa sổ cố định, tối đa 100.000 key, lượt bị từ chối không kéo dài cửa sổ).

### A — Bulkhead cho BCrypt

`HashingBulkhead` bọc mọi phép băm qua `BulkheadPasswordHasher`, áp dụng cho cả login và đăng ký. Semaphore công bằng giới hạn số request được vào và thời gian chờ; phép băm chạy trên pool platform thread riêng (`bcrypt-N`), xem mục "Cập nhật: bulkhead thread pool" bên dưới.

- `auth.login.hash-concurrency` (env `AUTH_LOGIN_HASH_CONCURRENCY`): số phép băm song song, cũng là số luồng băm. Mặc định `0` = số vCPU, tối thiểu 1 (Kaggle 4 vCPU → 4).
- `auth.login.hash-queue` (`AUTH_LOGIN_HASH_QUEUE`): số request được chờ. Mặc định `-1` = 16 × số permit.
- `auth.login.hash-max-wait` (`AUTH_LOGIN_HASH_MAX_WAIT`): thời gian chờ tối đa, mặc định `1s`.

Hàng đợi đầy hoặc chờ quá hạn → `503 LOGIN_BUSY` kèm `Retry-After: 1`. Metric Micrometer: `byteme.login.hash.active`, `byteme.login.hash.waiting`, `byteme.login.hash.rejected` (đọc được qua `/actuator/prometheus` khi Người 1 bật registry).

BCrypt giữ cost 10, không thử cost thấp hơn trên nhánh này.

### Timeout và bảo vệ tài nguyên

| Cấu hình | Giá trị | Env |
| --- | --- | --- |
| Hikari `connection-timeout` | 3 s (mặc định 30 s) | `DB_CONNECTION_TIMEOUT` (ms) |
| Connector/J `connectTimeout` / `socketTimeout` | 3 s / 30 s | `DB_CONNECT_TIMEOUT`, `DB_SOCKET_TIMEOUT` |
| `spring.transaction.default-timeout` | 10 s | `TX_DEFAULT_TIMEOUT` |
| Tomcat `max-connections` / `accept-count` | 2000 / 200 | `TOMCAT_MAX_CONNECTIONS`, `TOMCAT_ACCEPT_COUNT` |
| Tomcat `connection-timeout` | 5 s | `TOMCAT_CONNECTION_TIMEOUT` |

Virtual thread không giới hạn số luồng xử lý, nên giới hạn đặt ở tầng kết nối (Tomcat) và tài nguyên (pool DB). `GlobalErrors` ánh xạ `CannotCreateTransactionException`, `DataAccessResourceFailureException`, `TransactionTimedOutException`, `QueryTimeoutException` sang `503 SERVICE_UNAVAILABLE` + `Retry-After: 1` thay vì 500.

### Bảo mật

- **SEC-01:** ghim `org.webjars:swagger-ui` 5.36.0 (DOMPurify 3.4.17) trong `dependencyManagement`. springdoc 2.8.17 đã là bản 2.x mới nhất; springdoc 3.x yêu cầu Spring Boot 4.
- **SEC-02:** mọi response có `Content-Security-Policy` (`default-src 'none'`, script/style/ảnh chỉ từ `'self'`, `frame-ancestors 'none'`). Không dùng `'unsafe-inline'` cho script hay thẻ `<style>`; chỉ mở `style-src-attr 'unsafe-inline'` vì Swagger UI đặt style trên thuộc tính phần tử. Profile `prod` (`application-prod.yml`) tắt Swagger UI, `/v3/api-docs` và file tĩnh (`/openapi.yaml`).
- **SEC-05:** `ApiErrorController` thay `BasicErrorController`: mọi lỗi lọt ra ngoài MVC trả cùng dạng `ApiError` với HTTP status thật; `GET /error` gọi thẳng trả `404 NOT_FOUND`. Thêm `NoHandlerFoundException` vào handler 404 (cần khi prod tắt file tĩnh).

### Mở rộng ngang (phần mở rộng)

`compose.scale.yaml` chạy 2 replica backend sau Nginx. JWT đã stateless; chỉ bộ đếm login cần dùng chung nên `LoginRateLimiter` tách phần lưu trữ ra `LoginRateLimiter.Store`, có hai bản: `InMemoryLoginStore` (mặc định) và `RedisLoginStore` (script Lua `INCR` + `EXPIRE` nguyên tử, bật bằng `AUTH_LOGIN_STORE=redis`). Nginx ghi đè `X-Forwarded-For` bằng IP thật của client; backend bật `server.forward-headers-strategy=native` để Tomcat chỉ tin header này khi request đến từ proxy nội bộ.

## Cập nhật: bulkhead thread pool

**Vấn đề.** Bản đầu chạy BCrypt ngay trên virtual thread của request, Semaphore chỉ đếm số phép băm. JVM có một carrier thread mỗi vCPU (4 trên Kaggle). Virtual thread chỉ nhả carrier khi chờ I/O hoặc khóa; BCrypt tính liên tục khoảng 70 ms nên chiếm trọn carrier. Hệ quả:

- 2 permit: một nửa carrier bận băm. Bão login 2.000 tài khoản lạnh (L2 của thí nghiệm A) bị từ chối nhiều (`503 LOGIN_BUSY` khoảng 5–10 %).
- Tăng lên 4 permit thì L2 hết lỗi, nhưng cả 4 carrier có thể cùng bận băm. Kẻ dò mật khẩu làm browse đứng hình.

**Thay đổi.** Phép băm được giao cho `concurrency` platform thread riêng; virtual thread của request chờ `Future` (nhả carrier). CPU được hệ điều hành chia theo lát thời gian giữa luồng băm, carrier và MySQL. Mặc định `hash-concurrency` tăng từ nửa số vCPU lên bằng số vCPU.

**Số đo local** (một lần chạy mỗi cấu hình; MySQL, Redis, backend ghim 4 CPU; máy tạo tải ở CPU khác).

Dò mật khẩu: 100 luồng sai mật khẩu trên nhiều tài khoản, cùng 100 luồng duyệt thực đơn, 60 s. Không tấn công: browse P95 118 ms, 1.349 request/s.

| Cấu hình | Browse P95 | Browse P99 | Browse request/s |
| --- | --- | --- | --- |
| Virtual thread, 2 permit (bản cũ) | 607 ms | 1.171 ms | 420 |
| Virtual thread, 3 permit | 2.065 ms | 22.724 ms | 121 |
| Virtual thread, 4 permit | 8.975 ms | 12.262 ms | 26 |
| **Thread pool, 4 permit (mặc định mới)** | **522 ms** | 1.732 ms | 404 |

L2: ramp 0 → 500 VU, 180 s, mỗi vòng đăng nhập bằng mật khẩu với 1 trong 2.000 tài khoản, cache lạnh.

| Cấu hình | Lỗi (`503 LOGIN_BUSY`) | P95 toàn bộ | Browse P95 trong 60 s đầu | Request thành công/s |
| --- | --- | --- | --- | --- |
| Virtual thread, 2 permit (bản cũ) | 9,99 % | 798 ms | 196 ms | 640 |
| Thread pool, 2 permit | 12,88 % | 446 ms | 139 ms | 903 |
| Thread pool, 3 permit | 9,14 % | 803 ms | 94 ms | 721 |
| **Thread pool, 4 permit (mặc định mới)** | **5,18 %** | 1.006 ms | **64 ms** | 740 |

Đánh đổi:

- Khi máy bận, luồng băm phải chia CPU với carrier và MySQL nên số phép băm mỗi giây thấp hơn: lúc bị dò mật khẩu, 4 luồng băm chỉ xong khoảng 7 phép/s, bản cũ 2 permit xong 11 phép/s. Browse request/s gần như không đổi (404 so với 420), P95 tốt hơn, P99 xấu hơn (1.732 so với 1.171 ms). Chưa đo được CPU dư đi đâu.
- P95 toàn bộ của L2 tăng vì request login chờ trong hàng lâu hơn. Browse trong giai đoạn cache lạnh nhanh hơn 3 lần.
- L2 vẫn không về 0 % lỗi. 2.000 phép băm × 70 ms trên 4 vCPU dùng chung với MySQL và browse là giới hạn phần cứng. Client thật dùng refresh token (ADR-09) nên không đăng nhập lại liên tục.

Mỗi cấu hình chỉ chạy một lần. Hai lần chạy L2 bản cũ trên jar `ad7a778` cho lỗi 4,43 % và 5,33 %, còn trên jar master hiện tại là 9,99 %, nên chỉ nên so các dòng trong cùng một bảng. Cần đo lại trên Kaggle.

## Phương án đã loại

| Phương án | Lý do loại |
| --- | --- |
| Giảm BCrypt cost xuống 8 | Nhanh hơn khoảng 4 lần nhưng giảm 4 lần chi phí brute-force offline nếu lộ bảng `users`. Đề bài yêu cầu giữ cost 10. |
| Resilience4j Bulkhead/RateLimiter | Thêm một thư viện và cấu hình cho hai lớp vài chục dòng; không cần các tính năng khác (circuit breaker, retry). |
| Caffeine cho rate limiter | Caffeine không có thao tác "đếm có điều kiện rồi trả kết quả" nguyên tử gọn hơn `ConcurrentHashMap.compute`; TTL theo cửa sổ cố định của từng key vẫn phải tự quản lý. |
| Giữ phép băm trên virtual thread của request (bản đầu của ADR này) | Virtual thread không bị ngắt giữa chừng: phép băm giữ carrier tới khi xong. Với 4 permit trên 4 vCPU, browse P95 lên 9 s khi bị dò mật khẩu. Xem mục "Cập nhật". |
| Tắt hẳn Swagger ở mọi profile | Swagger vẫn hữu ích khi phát triển; chỉ tắt ở `prod`, còn lại bảo vệ bằng CSP. |

## Cách đo

**Test tự động** (`./mvnw test`):

- `RateLimiterTest`, `platform/security/LoginRateLimiterConcurrencyTest`: quota đúng dưới tranh chấp, dọn bucket, giới hạn số key.
- `HashingBulkheadTest`: không bao giờ quá `concurrency` phép băm cùng lúc; hàng đợi đầy bị từ chối ngay; chờ quá hạn bị từ chối.
- `AuthWebAndServiceTest#loginBulkheadFullReturns503WithRetryAfter`: 503 + `Retry-After`.
- `ResourceTimeoutIntegrationTest`: pool 1 kết nối bị giữ → `GET /api/foods` nhận 503 sau khoảng 250 ms thay vì treo.
- `SecurityHardeningIntegrationTest`: CSP trên Swagger và API, bundle không còn DOMPurify 3.3.2, `/error` chuẩn hóa, profile `prod` tắt Swagger.

**Micro-benchmark rate limiter** (B):

```sh
./mvnw test -Dtest=RateLimiterBenchmark -Dbench=true -Dsurefire.failIfNoSpecifiedTests=false
```

**Tải login + browse** (A): `scripts/k6/login-browse.js`, chạy với jar trước (tag `phase1-final`) và sau (nhánh này), cùng cấu hình, 3 lần lấy trung vị.

**ZAP:** quét lại sau khi sửa, kết quả ở `zap/phase2-*`.

## Kết quả

Số đo dưới đây lấy trên **máy local** (i7-1185G7; backend và MySQL ghim vào 4 vCPU), không phải Kaggle.
Đo trên Kaggle bằng `scripts/k6/login-browse.js` vẫn còn chờ notebook của Người 1. Chi tiết và số thô:
`kaggle/results/phase2-auth-resilience/`.

### A — Bulkhead BCrypt (Người 4)

**Vấn đề:** 100 luồng login liên tục chạy song song với 50 người browse đẩy browse P95 từ 76 ms lên 9.881 ms, RPS browse từ 694 xuống 8,6.
**Nguyên nhân:** mỗi login là một phép băm BCrypt cost 10 (khoảng 230 ms CPU trên máy đo). Không có giới hạn nên 100 phép băm cùng chiếm 4 vCPU.
**Giải pháp:** `HashingBulkhead` + `BulkheadPasswordHasher`; cấu hình trong `application.yml` (`auth.login.hash-*`); `AuthErrors` trả 503.
**Phương án đã loại:** giảm cost BCrypt; thread pool riêng; Resilience4j; số permit = số vCPU (đo được: browse P95 vẫn 8,4 s).

| Chỉ số (browse, khi có bão login) | Trước | Sau |
| --- | --- | --- |
| P95 (ms) | 9.881 | 430 |
| Throughput (RPS) | 8,6 | 202 |
| Lỗi (%) | 0 | 0 |

**Đánh đổi:** login thành công giảm từ 16,6/s xuống 6,2/s; trong bão 98% lượt login nhận 503 và phải thử lại. Biên dưới 500 ms còn mỏng (lần chạy đầu sau khởi động: 787 ms). Phần chậm còn lại do client bỏ qua `Retry-After` gửi khoảng 300 request/s nhận 503.

### B — Rate limiter không khóa toàn cục (Người 4)

**Vấn đề:** mọi request login xếp hàng qua một `synchronized`; lượt dọn 100.000 bucket chặn mọi luồng khoảng 37 ms (16 luồng).
**Nguyên nhân:** `synchronized` trên `HashMap` dùng chung, dọn rác trong khóa.
**Giải pháp:** `InMemoryLoginStore` dùng `ConcurrentHashMap.compute`, dọn rác do một luồng thắng CAS.
**Phương án đã loại:** Caffeine, Resilience4j RateLimiter.

| Chỉ số (micro-benchmark, 8 luồng) | Trước | Sau |
| --- | --- | --- |
| Throughput (lượt/s) | 514.741 | 3.209.277 |
| Độ trễ tối đa của luồng khác khi dọn 100.000 bucket (µs, 16 luồng) | 36.981 | 4.118 |

**Đánh đổi:** không đổi số đo k6. Bản cũ đã xử lý được 0,5 triệu lượt/s, cao hơn rất nhiều so với tốc độ BCrypt cho phép (10–20 login/s), nên B không phải nút thắt thực tế. Code tách thêm một lớp `Store`.

### Bảo mật

| Mục | Trước | Sau (kiểm bằng test, `curl`, Chrome headless) |
| --- | --- | --- |
| SEC-01 | DOMPurify 3.3.2 | DOMPurify 3.4.17 |
| SEC-02 | Không có CSP | CSP trên mọi response; Swagger render đủ 18 operation, 0 vi phạm CSP; `prod` tắt Swagger |
| SEC-05 | `GET /error` → 500, `status: 999` | 404 `NOT_FOUND`, body `ApiError` chuẩn |

Đợt quét ZAP lại **chưa chạy** (máy thiếu dung lượng đĩa để tải image ZAP). Vì vậy tiêu chí "ZAP không còn cảnh báo Medium" chưa được xác nhận. Bằng chứng tạm thời: `zap/phase2-manual-verification/`.

### Mở rộng ngang

Đã kiểm tra chức năng: chia tải 5/5, quota dùng chung đúng 10 lượt trên hai instance, không tin `X-Forwarded-For` giả (`scale-out-check.txt`). Chưa đo hiệu năng.
