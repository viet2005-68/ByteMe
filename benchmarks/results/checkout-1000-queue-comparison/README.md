# Thử giảm 503 cho 1.000 checkout × 10 món — 13/12/2026

Cùng workload và điều kiện được mô tả trong
[benchmark ban đầu](../checkout-1000-ten-foods/README.md): 1.000 khách, mỗi
khách chọn 10 món khác nhau từ 17 món, một request checkout không retry;
tồn mỗi món 10.000. MySQL 8.4, Redis 7.4, Java 21 cùng host cục bộ 12 CPU
logic và RAM 7,4 GiB; 50 kết nối Hikari. Các lượt không xen kẽ; 3 lượt chờ dài
dùng cùng JVM và auth cache, seed/cache menu reset trước mỗi lượt. Không phải
đánh giá production hay cam kết SLO.

| Đồng thời | Hàng chờ | Chờ admission tối đa | Timeout client | Lượt | 201 | 503 CHECKOUT_BUSY | P95 của 201 (ms) | Max 201 (ms) |
|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| 32 | 500 | 4 s | 30 s | 1–3 | 84 / 107 / 129 | 916 / 893 / 871 | 6.726 / 5.914 / 5.241 | xem dữ liệu thô |
| 8 | 1.000 | 25 s | 30 s | 1 | 773 | 227 | 25.015 | xem dữ liệu thô |
| 16 | 1.000 | 25 s | 30 s | 1 | 768 | 232 | 25.004 | xem dữ liệu thô |
| 32 | 1.000 | 25 s | 30 s | 1 | 847 | 153 | 25.468 | xem dữ liệu thô |
| 32 | 1.000 | 60 s | 90 s | 1 | 1.000 | 0 | 29.723 | 30.902 |
| 32 | 1.000 | 60 s | 90 s | 2 | 1.000 | 0 | 20.262 | 21.468 |
| 32 | 1.000 | 60 s | 90 s | 3 | 1.000 | 0 | 20.837 | 21.812 |

Tất cả các lượt có đúng 1.000 POST; không có 503 tài nguyên DB, 409 do khóa,
409 hết kho hay lỗi khác. Invariant SQL đạt: mỗi đơn tạo thành công có 10 món,
giỏ còn lại đủ 10 món, không đơn trùng, không giao nhau giữa khách có đơn và
khách còn giỏ, tồn 17 món đúng. Không có timeout Hikari trong snapshot.

Trong case thử hữu hạn này, cho phép đợi đủ lâu tránh được 503; không đảm bảo
trước tải cao hơn, tải kéo dài, nhiều phiên bản hay khi DB/broker lỗi. Bản
chờ dài dùng timeout client 90 giây: lượt đầu có P99 30.339 ms và một request
mất 30.902 ms. Nếu client/proxy ngắt ở 30 giây, thử nghiệm này không đảm bảo
client nhận được kết quả; chưa chạy lại với timeout 30 giây trong cấu hình
chờ dài. Bản thân việc đợi lâu giữ kết nối HTTP và có thể tạo thêm áp lực.
Không có retry hoặc Idempotency-Key trong workload.

Không thay đổi default ứng dụng dựa trên thử nghiệm này. Kịch bản và runner:
`kaggle/k6/checkout-1000-ten-foods.js` / `benchmarks/write-full/run.sh`.
Biến môi trường cho cấu hình chờ dài: `CHECKOUT_MAX_CONCURRENCY=32`,
`CHECKOUT_QUEUE_SIZE=1000`, `CHECKOUT_MAX_WAIT=60s`,
`BYTEME_REQUEST_TIMEOUT=90s`, `BYTEME_WRITE_MODES=thousand10`,
`BYTEME_VU_SCALE=2`. File raw nằm ở các thư mục `../checkout-1000-queue-8/`,
`../checkout-1000-queue-16/`, `../checkout-1000-queue-32/` và
`../checkout-1000-queue-long/`.
