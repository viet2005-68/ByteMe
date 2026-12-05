# Kết quả Người 4: Auth, độ sẵn sàng và bảo mật (mũi A, B)

ADR: `docs/phase2/ADR-04-auth-do-san-sang-bao-mat.md`.

> **Các số dưới đây đo trên máy local, không phải Kaggle.** Chúng chỉ để so sánh trước/sau trên cùng một
> máy. Số chính thức cần Người 1 chạy lại trên Kaggle CPU bằng `scripts/k6/login-browse.js`, với jar
> trước/sau và cùng seed.

## Môi trường đo local

- Intel i7-1185G7 (4 nhân, 8 luồng). Backend và MySQL 8.4 (Docker) bị ghim vào CPU 0–3, tức 4 vCPU giống
  Kaggle. Bộ tạo tải chạy trên CPU 4–7 (luồng siêu phân luồng của cùng 4 nhân, nên vẫn tranh một phần
  tài nguyên).
- JDK 23 chạy jar Java 21. Seed: `src/main/resources/db/seed.sql` (18 món, 8 tài khoản).
- Rate limiter được nới (`AUTH_LOGIN_EMAIL_LIMIT=1000000`, `AUTH_LOGIN_IP_LIMIT=1000000`), giống notebook Kaggle.
- **Trước** = jar build từ `master` (`3654abe`, đã gồm phần của Người 3). **Sau** = jar từ nhánh này.
- Máy không có k6, nên tải được tạo bằng `login_browse_load.py`, cùng kịch bản với `scripts/k6/login-browse.js`:
  - 50 người dùng browse: `GET /api/foods`, `/api/foods/search`, `/api/foods/1`, rồi nghỉ 0,1 s.
  - Cùng lúc, 100 luồng login liên tục `POST /api/auth/token`. Các luồng này **không** lùi lại khi nhận 503,
    giả lập client xấu bỏ qua `Retry-After`; đây là trường hợp xấu nhất cho bulkhead.
  - Sau mỗi lần khởi động jar, chạy 35 s tải nhẹ để làm nóng JIT. Mỗi lần đo bỏ 5 s đầu, đo 30 s; mỗi
    cấu hình 3 lần, lấy trung vị. Số thô trong `raw/`, bảng sinh bằng `summarize.py`.

## A: Bulkhead BCrypt, login + browse song song

| Cấu hình | Browse P50 (ms) | Browse P95 (ms) | Browse P99 (ms) | Browse RPS | Browse lỗi (%) | Login OK/s | Login OK P95 (ms) | Login 503 (%) |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Trước, chỉ browse | 34,0 | 76,3 | 147,4 | 694,3 | 0 | — | — | — |
| Sau, chỉ browse | 29,6 | 70,0 | 126,4 | 737,3 | 0 | — | — | — |
| **Trước, login + browse** | 5.299 | **9.881** | 11.538 | 8,6 | 0 | 16,6 | 9.649 | 0 |
| **Sau, login + browse** (mặc định: 2 permit) | 185,7 | **429,9** | 650,9 | 202,3 | 0 | 6,2 | 1.655 | 98,0 |
| Sau, `AUTH_LOGIN_HASH_CONCURRENCY=1` | 244,9 | 539,3 | 722,5 | 163,0 | 0 | 2,2 | 1.673 | 99,3 |
| Sau, `AUTH_LOGIN_HASH_CONCURRENCY=4` (= số vCPU) | 4.367 | 8.431 | 11.731 | 9,6 | 7,8 | 15,9 | 9.678 | 7,6 |

P95 browse từng lần chạy (login + browse):

| Cấu hình | Lần 1 | Lần 2 | Lần 3 |
| --- | --- | --- | --- |
| Trước | 12.473 | 7.317 | 9.881 |
| Sau (2 permit) | 787 | 430 | 430 |
| Sau (1 permit) | 678 | 539 | 394 |
| Sau (4 permit) | 9.054 | 8.430 | 8.431 |

Nhận xét:

- Khi không có login, trước và sau như nhau. Bulkhead không làm chậm luồng đọc.
- Có bão login, bản trước để BCrypt chiếm cả 4 vCPU: browse P95 từ 76 ms lên 9,9 s và throughput browse
  còn 8,6 RPS. Bản sau giữ browse P95 ở 430 ms (dưới ngưỡng 500 ms) và 202 RPS.
- Biên an toàn còn mỏng. Lần chạy đầu sau khi khởi động là 787 ms, và browse vẫn chậm hơn lúc không có
  login khoảng 3,6 lần về RPS. Phần chậm còn lại chủ yếu do 100 luồng xấu gửi khoảng 300 request/s nhận
  503 ngay (parse JSON, filter, ghi lỗi), không còn do BCrypt: giảm xuống 1 permit không cải thiện thêm.
  Client tuân thủ `Retry-After` (như kịch bản k6) sẽ tạo ít tải hơn nhiều.
- Đánh đổi: login thành công giảm từ 16,6/s xuống 6,2/s, và 98% lượt login trong bão nhận 503.
- Đặt số permit bằng số vCPU (4) không bảo vệ được gì, vì MySQL và luồng đọc cũng cần CPU. Vì vậy mặc
  định là nửa số vCPU.

## B: Rate limiter, micro-benchmark

`rate-limiter-bench.md`. Ở 8 luồng, bản `ConcurrentHashMap.compute` đạt khoảng 3,2 triệu lượt/s, gấp 6
lần bản `synchronized` (0,5 triệu lượt/s). Độ trễ của luồng khác trong lúc dọn 100.000 bucket giảm từ
khoảng 37 ms xuống khoảng 4 ms (16 luồng).

Cần nói rõ: ngay cả bản pha 1 cũng xử lý được 0,5 triệu lượt/s, trong khi BCrypt chỉ cho khoảng 10–20
login/s trên 4 vCPU. B không phải nút thắt của luồng login. Cải tiến này giảm tranh chấp khóa và độ
trễ đuôi lúc dọn rác, nhưng gần như không đổi số đo k6.

## Mở rộng ngang

`scale-out-check.txt`, chạy `compose.yaml` cùng `compose.scale.yaml` (2 replica sau Nginx, Redis):

- Nginx chia 5/5 request cho hai replica.
- Quota email dùng chung: đúng 10 lần login sai (401) trên cả hai instance, lần 11 và 12 nhận 429.
- Key IP trong Redis là IP thật của client; header `X-Forwarded-For` giả từ client bị Nginx ghi đè.

Chưa đo hiệu năng hai instance. Trên cùng 4 vCPU, hai JVM chia nhau CPU với MySQL nên khó nhanh hơn
một instance. Cần đo trên Kaggle để có kết luận.

## Tái hiện

```sh
# Micro-benchmark B
./mvnw test -Dtest=RateLimiterBenchmark -Dbench=true -Dsurefire.failIfNoSpecifiedTests=false

# Tải A (backend đã chạy ở :8080 với rate limiter được nới)
taskset -c 4-7 python3 kaggle/results/phase2-auth-resilience/login_browse_load.py \
  --browse 50 --login 100 --seconds 30 --warmup 5 --out raw/<cấu-hình>-login-browse-<lần>.json
python3 kaggle/results/phase2-auth-resilience/summarize.py kaggle/results/phase2-auth-resilience/raw

# Hoặc dùng k6 (trên Kaggle)
k6 run -e BASE_URL=http://localhost:8080 -e BROWSE_VUS=200 -e LOGIN_VUS=100 scripts/k6/login-browse.js
```
