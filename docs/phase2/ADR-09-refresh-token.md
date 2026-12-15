# ADR-09 — Refresh token: xoay vòng, phát hiện dùng lại, đăng xuất

Nhánh: `phase2/refresh-token`. Nối tiếp ADR-04 (bulkhead BCrypt) và ADR-08 (rate limiting).

## Vấn đề

| Mã | Vấn đề | Dẫn chứng |
| --- | --- | --- |
| T1 | Chỉ có một cách lấy access token là gửi mật khẩu. Hết hạn token (5400 s) thì client phải hỏi lại mật khẩu, hoặc lưu mật khẩu để tự đăng nhập lại. Mỗi lần như vậy tốn một phép băm BCrypt (khoảng 70 ms CPU) và đi qua bulkhead 2 permit. | `AuthController.token`, `auth.jwt.ttl-seconds: 5400` |
| T2 | Bulkhead bảo vệ được luồng đọc, nhưng khi nhiều người đăng nhập cùng lúc thì phần vượt quá trả `503 LOGIN_BUSY`. Thí nghiệm A, L2 (mỗi vòng lặp k6 đăng nhập lại bằng mật khẩu): lỗi 5,12 %, toàn bộ là `503 LOGIN_BUSY` của `/api/auth/token`. | `Thí nghiệm A bản cuối.txt`, `kaggle/k6/mixed-distinct.js` |
| T3 | Không có đăng xuất. JWT không thu hồi được, nên client chỉ xóa token ở phía mình. | `SecurityConfiguration` |

T2 phần lớn do cách đo: client thật không đăng nhập lại mỗi vài giây. Nhưng T1 làm cho client thật cũng phải gửi mật khẩu mỗi lần token hết hạn, nên số lần băm BCrypt tăng theo số phiên và thời gian dùng, không chỉ theo số lần người dùng chủ động đăng nhập.

## Quyết định

Sau khi đăng nhập bằng mật khẩu, server cấp thêm một **refresh token**. Client dùng nó để lấy access token mới mà không cần gửi lại mật khẩu.

### API

| Endpoint | Body | Kết quả |
| --- | --- | --- |
| `POST /api/auth/token` | `{email, password}` | `200`; response có thêm `refreshToken`, `refreshExpiresIn` (giây) |
| `POST /api/auth/refresh` | `{refreshToken}` | `200` với access token mới và refresh token mới. Token sai, hết hạn hoặc đã dùng: `401 INVALID_REFRESH_TOKEN`. Tài khoản bị khóa: `403 ACCOUNT_NOT_ACTIVE` |
| `POST /api/auth/logout` | `{refreshToken}` | Luôn `204`, kể cả khi token không hợp lệ, để không lộ token nào còn sống |

Các response đều có `Cache-Control: no-store`. Ba endpoint dùng chung chuỗi filter công khai với `/api/auth/token` (không cần JWT).

### Thiết kế token

- **Dạng token:** 256 bit từ `SecureRandom`, mã hóa base64url (43 ký tự). Token là chuỗi ngẫu nhiên, không phải JWT, nên không chứa thông tin gì và chỉ server tra được.
- **Lưu trữ:** bảng `refresh_tokens` (`V9__refresh_tokens.sql`) chỉ lưu SHA-256 của token. Ai đọc được bảng cũng không dùng được token. Không cần BCrypt vì token có 256 bit ngẫu nhiên, không dò được như mật khẩu.
- **Xoay vòng:** mỗi lần refresh, token cũ được đánh dấu `used_at` và một token mới được cấp trong cùng họ (`family_id`). Câu `UPDATE ... WHERE used_at IS NULL AND revoked_at IS NULL AND expires_at > ?` là nguyên tử, nên nhiều request cùng gửi một token thì chỉ một request thắng (test: 8 request song song cho ra 1 × 200 và 7 × 401).
- **Phát hiện dùng lại:** token đã dùng hoặc đã thu hồi mà bị gửi lại thì toàn bộ họ bị thu hồi. Chỉ có hai khả năng: token bị lộ, hoặc client gửi trùng. Trong cả hai trường hợp, kẻ cầm token lộ mất phiên và người dùng thật phải đăng nhập lại. Các phiên khác của cùng tài khoản (thiết bị khác) không bị ảnh hưởng.
- **Thời hạn:** mỗi token sống `auth.refresh.ttl` (14 ngày). Cả họ không sống quá `auth.refresh.max-lifetime` (30 ngày) kể từ lần đăng nhập bằng mật khẩu, nên token bị lộ không thể gia hạn mãi.
- **Kiểm tra lại tài khoản:** mỗi lần refresh đọc lại `users.status`. Tài khoản không còn `ACTIVE` thì thu hồi cả họ và trả `403`.
- **Dọn dẹp:** `RefreshTokenMaintenance` chạy mỗi `auth.refresh.cleanup-interval` (1 giờ), xóa token hết hạn quá 1 ngày, mỗi lượt tối đa 10 × 1000 dòng.
- **Transaction:** `refresh` dùng `@Transactional(noRollbackFor = AuthFailure.class)`. Khi phát hiện dùng lại, lệnh thu hồi họ vẫn được commit dù request trả `401`.

### Cấu hình

| Thuộc tính | Biến môi trường | Mặc định |
| --- | --- | --- |
| `auth.refresh.ttl` | `AUTH_REFRESH_TOKEN_TTL` | `14d` |
| `auth.refresh.max-lifetime` | `AUTH_REFRESH_TOKEN_MAX_LIFETIME` | `30d` |
| `auth.refresh.cleanup-interval` | `AUTH_REFRESH_TOKEN_CLEANUP_INTERVAL` | `PT1H` |

Gateway (ADR-08) không thêm location riêng: `/api/auth/refresh` và `/api/auth/logout` rơi vào `per_ip` 50 r/s. Refresh không chạy BCrypt, và token 256 bit không dò được, nên không cần giới hạn chặt như `/api/auth/token`.

## Kết quả đo

Đo trên máy local, chưa phải Kaggle. MySQL, Redis và backend cùng bị giới hạn 4 CPU (`cpuset 0-3`). Máy đo là một client Python mô phỏng k6 L2: ramp 0 → 500 VU, 180 s, 2.000 tài khoản `bench`, cache đăng nhập lạnh (JVM mới, Redis `FLUSHALL`).

- **L2 (`mixed-distinct`):** mỗi vòng lặp đăng nhập bằng mật khẩu rồi duyệt thực đơn, tìm kiếm, xem giỏ.
- **L3 (`mixed-refresh`):** mỗi VU đăng nhập một lần, sau đó mỗi vòng lặp gọi `/api/auth/refresh` thay cho đăng nhập.

| Chỉ số | L2: đăng nhập lại mỗi vòng | L3: refresh token |
| --- | --- | --- |
| Tổng request | 127.876 | 151.904 |
| RPS thành công | 639,7 | 847,5 (+32 %) |
| P95 toàn bộ | 798 ms | 533 ms |
| P99 toàn bộ | 1.381 ms | 737 ms |
| Tỉ lệ lỗi | 9,99 % (12.770 × `503 LOGIN_BUSY`) | 0 % |
| Số lần băm BCrypt | 31.969 lượt đăng nhập | 500 (một lần mỗi VU) |
| P95 của bước gia hạn | 1.336 ms (`/api/auth/token`) | 579 ms (`/api/auth/refresh`, 37.476 lượt, đều 200) |

P95 của các endpoint đọc gần như không đổi (foods 528 → 557 ms, search 458 → 471 ms, cart 542 → 498 ms). Lý do là bulkhead của ADR-04 đã giữ BCrypt không lấn sang luồng đọc. Thứ refresh token loại bỏ được là `503` ở bước đăng nhập lại.

Kịch bản L3 đã được thêm vào bộ đo Kaggle (`kaggle/k6/mixed-refresh.js`, `NEEDS_BENCH_SEED` trong `kaggle/bench/run_suite.py`). Số liệu Kaggle còn chờ.

## Giới hạn và việc còn lại

- **L2 không đổi:** kịch bản L2 vẫn gửi mật khẩu mỗi vòng lặp, nên vẫn gặp `503` khi cache đăng nhập còn lạnh. Đó là bài đo "bão đăng nhập bằng mật khẩu", không phải hành vi của client thật. Vấn đề gốc là BCrypt chạy trên virtual thread giữ chặt carrier thread (chỉ có 4 carrier), nên tăng permit lên 4 làm browse P95 vọt lên 8,6 s khi bị dò mật khẩu. Hướng xử lý đề xuất (chưa làm): chuyển BCrypt sang một pool platform thread riêng.
- **Access token vẫn sống 5400 s và không thu hồi được:** đăng xuất chỉ thu hồi refresh token. Access token đã cấp vẫn dùng được đến khi hết hạn. Khi đã có refresh token, có thể rút `auth.jwt.ttl-seconds` xuống 15 phút mà client không phải gửi lại mật khẩu thường xuyên hơn. Việc này chưa làm vì cần thống nhất với phía client.
- **Client phải lưu refresh token an toàn:** API trả token trong body JSON. Với trình duyệt, nên giữ token trong bộ nhớ hoặc chuyển sang cookie `HttpOnly; Secure; SameSite=Strict` khi có frontend.
- **Hai tab cùng refresh một token:** tab chậm hơn gửi token đã dùng, cả họ bị thu hồi và người dùng phải đăng nhập lại. Đây là đánh đổi có chủ ý của phát hiện dùng lại. Client nên dùng chung một lần refresh giữa các tab.

## Kiểm thử

- `AuthWebAndServiceTest`: response đăng nhập có refresh token; `/api/auth/refresh` đổi token và map lỗi sang `401`; `/api/auth/logout` trả `204`.
- `RefreshTokenIntegrationTest` (Testcontainers MySQL 8.4), 7 test:
  - DB chỉ lưu hash;
  - xoay vòng, và JWT mới giải mã được;
  - dùng lại token thì thu hồi cả họ, phiên khác không bị ảnh hưởng;
  - đăng xuất gọi nhiều lần vẫn đúng;
  - token hết hạn hoặc sai định dạng trả `401`;
  - tài khoản bị khóa trả `403` và họ token bị thu hồi;
  - 8 request song song với cùng một token cho ra đúng 1 × 200.
