# Bộ đo cục bộ

Chạy `./mvnw -DskipTests package` rồi `benchmarks/full-suite/run.sh`. Cần Docker,
Java 21, Node.js, Python 3, OpenSSL, curl và k6. Script tạo MySQL 8.4 và Redis
7.4 riêng, dùng cổng ngẫu nhiên và xóa container sau khi chạy; ứng dụng dùng
cổng 18080, cần để trống. Dùng `BYTEME_BENCH_OUT` chọn thư mục mới cho mỗi lượt để tránh trộn số liệu. Database hoàn toàn riêng. Flash Sale, thông báo và
báo cáo worker tắt; benchmark không đo các luồng đó.

Mặc định chạy 3 lượt cho 5 kịch bản k6 (`browse`, `phase1-mixed`,
`mixed-distinct`, `checkout`, `order-lifecycle`) ở tối đa 100 VU, 36 giây mỗi lượt; sau đó nạp
bộ dữ liệu 50.000 đơn, đo browse và hàng đợi nhân viên ở 50 và 100 VU.
Các lượt k6 dùng cùng database và trạng thái cache; checkout thêm dữ liệu.
Các thông số điều khiển: `BYTEME_VU_SCALE`, `BYTEME_TIME_SCALE`,
`BYTEME_REPS`, `BYTEME_READ_VUS`, `BYTEME_WARM_SECONDS`,
`BYTEME_DURATION_SECONDS`, `BYTEME_K6`, `BYTEME_JAR`, `BYTEME_BENCH_OUT`.
Để chạy theo thang chuẩn của k6, đặt hai biến scale bằng 1 (tối đa 500 VU,
180 giây/lượt). Máy cục bộ chia tài nguyên cho ứng dụng, MySQL, Redis và
trình phát tải; không so sánh trực tiếp với Kaggle hay môi trường production.

`python3 benchmarks/full-suite/summarize.py` tổng hợp P95, lỗi HTTP và số request từ kết quả. Đặt `BYTEME_ONLY_READ=1` để chỉ chạy phần đọc trên seed lớn. Các lần lặp k6 giữ cache và database, do đó không độc lập.

Có thể chọn JAR/schema cũ bằng `BYTEME_JAR` và `BYTEME_SCHEMA`; `BYTEME_VIRTUAL_THREADS` mặc định false. Chạy riêng k6 bằng `BYTEME_K6_ONLY=1`, chọn kịch bản bằng `BYTEME_SCENARIOS`, bỏ seed benchmark bằng `BYTEME_SKIP_BENCH_SEED=1`.
