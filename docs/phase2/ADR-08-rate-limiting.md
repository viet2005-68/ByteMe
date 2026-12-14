# ADR-08 — Rate limiting hai lớp: API Gateway và backend

Nhánh: `phase2/rate-limiting`. Flash Sale chưa nằm trong phạm vi nhánh này.

## Vấn đề (đọc từ code sau ADR-04)

| Mã | Vấn đề | Dẫn chứng |
| --- | --- | --- |
| R1 | Quota email tính mọi lượt đăng nhập, kể cả lượt đúng. Ai cũng khóa được tài khoản người khác 15 phút bằng 10 lần sai; người dùng đăng nhập đúng lần thứ 11 cũng nhận 429. | `controller/AuthController.java` gọi `limiter.email(email)` trước khi kiểm tra mật khẩu |
| R2 | `POST /api/auth/register` không có giới hạn. Đăng ký băm BCrypt qua cùng bulkhead với đăng nhập (2 permit), nên spam đăng ký làm login trả `503 LOGIN_BUSY`. | `LoginIpFilter.shouldNotFilter` chỉ nhận `/api/auth/token` |
| R3 | Không API nào khác có giới hạn: đặt đơn khóa dòng `foods`, tìm kiếm công khai chạy `LIKE '%q%'` không cache, danh sách đơn chạy thêm câu COUNT. | `SecurityConfiguration`, `FoodRepository.searchActive` |
| R4 | Nginx trong `compose.scale.yaml` chỉ chia tải; request thừa vẫn vào JVM. Trong bão login của ADR-04, khoảng 300 request/s nhận 503 vẫn tốn CPU backend. | `deploy/nginx.conf` |

## Giải pháp

### Lớp 1 — API Gateway (Nginx, `deploy/nginx.conf`)

Gateway Offloading: chặn thô theo IP trước khi request vào JVM, trả `429` với body `ApiError` và `Retry-After: 1`.

| Location | Zone | Tốc độ | Burst |
| --- | --- | --- | --- |
| `/api/auth/token`, `/api/auth/register` | `auth_ip` (IP) | 1 r/s | 10 |
| `/api/foods/search` | `search_ip` (IP) | 10 r/s | 20 |
| `/api/orders*`, `/api/cart*` | `per_ip` + `per_token` (chuỗi `Authorization`) | 50 r/s + 5 r/s | 100 + 10 |
| Còn lại | `per_ip` | 50 r/s | 100 |

Gateway không kiểm tra JWT, nên `per_token` chỉ là giới hạn phụ: đổi token giả là có bucket mới, vì vậy luôn đi kèm `per_ip`. `/actuator/*` trừ `/actuator/health` trả 404 ở gateway.

### Lớp 2 — Backend (quota chính xác)

Dùng chung `LoginRateLimiter.Store` (bộ nhớ, hoặc Redis khi `AUTH_LOGIN_STORE=redis`). Store có thêm `peek` (xem quota không tính lượt) và `reset`.

**Đăng nhập (R1):** chỉ lượt sai mật khẩu (`401 INVALID_CREDENTIALS`) bị tính.

- Cặp email + IP: `auth.login.email-limit` (10/900 s). Lượt được giữ **trước** khi kiểm tra mật khẩu để nhiều request song song không vượt quota; đăng nhập đúng xóa bộ đếm của cặp.
- Riêng email trên mọi IP: `auth.login.email-global-limit` (50/900 s), chặn dò mật khẩu rải từ nhiều IP. Muốn khóa tài khoản người khác, kẻ tấn công cần ít nhất 5 IP thay vì 1.
- Theo IP, mọi lượt: `auth.login.ip-limit` (100/900 s), giữ như ADR-04.

**Đăng ký (R2):** `LoginIpFilter` đếm thêm `POST /api/auth/register` theo IP, `auth.register.ip-limit` (5/3600 s), trả `429 REGISTER_RATE_LIMITED`.

**API (R3):** `ApiRateLimitFilter` đặt ngay sau `BearerTokenAuthenticationFilter` để biết tài khoản. Quota trên mỗi cửa sổ `byteme.rate-limit.window-seconds` (60 s):

| Quy tắc | Request | Đếm theo | Mặc định |
| --- | --- | --- | --- |
| `checkout` | `POST /api/orders` | tài khoản | 10 |
| `cart-write` | `POST/PUT/DELETE /api/cart/**` | tài khoản | 60 |
| `order-read` | `GET /api/orders/**` | tài khoản | 120 |
| `search` | `GET /api/foods/search` | IP | 60 |

Vượt quota trả `429 RATE_LIMITED` + `Retry-After` mà không chạm DB. Khác đăng nhập (Redis lỗi thì trả 503), khi Redis lỗi thì filter API **cho request đi tiếp** và ghi log tối đa mỗi 10 s: giới hạn này bảo vệ tài nguyên, không bảo vệ mật khẩu, nên Redis gián đoạn không được làm dừng đặt món.

Tắt toàn bộ lớp API bằng `API_RATE_LIMIT_ENABLED=false`. `kaggle/bench/run_suite.py` và `benchmarks/read-perf/run-application.sh` tắt mặc định, vì k6 chạy từ một IP với ít tài khoản; nếu không tắt, các kịch bản cũ sẽ đo 429 thay vì đo hệ thống.

## Phương án đã loại

| Phương án | Lý do loại |
| --- | --- |
| Chỉ rate limit ở gateway | Nginx OSS không đọc được JWT, không phân biệt được tài khoản hay lượt sai mật khẩu; request đi thẳng vào backend sẽ không bị giới hạn. |
| Chỉ rate limit trong backend | Request thừa vẫn tốn CPU parse/filter của JVM (R4). |
| Spring Cloud Gateway / Kong làm gateway | Thêm một tiến trình JVM hoặc dịch vụ tranh 4 vCPU với backend và MySQL; Nginx đã có sẵn. |
| Bucket4j / Resilience4j RateLimiter | Store hiện có (ConcurrentHashMap + Lua trên Redis) đủ cho cửa sổ cố định; không thêm thư viện, giống lý do ở ADR-04. |
| Token bucket / sliding window | Cửa sổ cố định cho phép tối đa gấp đôi quota quanh ranh giới cửa sổ. Chấp nhận được với quota bảo vệ tài nguyên; đổi thuật toán phải viết lại cả hai store. |
| Khóa đăng nhập theo email cho mọi lượt (như cũ) | Lỗi R1. |

## Cách đo

**Test tự động:**

- `platform/security/RateLimitPolicyTest`: đăng nhập đúng không tốn quota; lượt sai từ IP khác không khóa chủ tài khoản; lượt sai rải nhiều IP khóa email; đăng ký có quota riêng; filter API đếm theo tài khoản/IP, trả 429 đúng dạng, cho request đi tiếp khi store lỗi.
- `LoginIpFilterTest`: đăng ký vượt quota trả `REGISTER_RATE_LIMITED`.
- `AuthWebAndServiceTest`: controller chỉ tính `INVALID_CREDENTIALS`, không tính `ACCOUNT_NOT_ACTIVE`, bị khóa thì không chạy BCrypt.
- `RedisLoginStoreIntegrationTest`: `peek`/`reset` trên Redis; lượt sai ở instance này khóa email ở instance kia.

**Gateway:** đã chạy Nginx với backend giả (Docker): login vượt burst 10 nhận 429, search vượt burst 20 nhận 429, cùng token gửi `POST /api/orders` vượt burst 10 nhận 429, `/actuator/prometheus` trả 404, body 429 cùng dạng `ApiError`.

**Tải (chưa chạy):** lặp lại kịch bản login + browse của ADR-04 (100 luồng login bỏ qua `Retry-After`, 50 người browse) qua `compose.yaml` + `compose.scale.yaml`, so sánh:

1. Gateway không rate limit (cấu hình trước nhánh này) với gateway có rate limit: browse P95, RPS và CPU java.
2. Chỉ browse, có và không có gateway: chi phí thêm một hop.

Mỗi cấu hình 3 lần, lấy trung vị; số thô lưu `kaggle/results/phase2-rate-limiting/`.

## Đánh đổi

- Thêm một lượt đọc/ghi store cho mỗi request khớp quy tắc; với Redis là một round-trip mạng.
- Khách dùng chung IP (NAT, wifi quán) chia nhau quota tìm kiếm và quota đăng ký; quota theo IP ở gateway cũng vậy.
- Kẻ tấn công có từ 5 IP trở lên vẫn khóa được email người khác trong 15 phút qua quota riêng theo email.
