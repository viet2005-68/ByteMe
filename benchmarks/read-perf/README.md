# Đo luồng đọc ByteMe trên máy cục bộ

Baseline chính thức vẫn ở [Kaggle](../../kaggle/results/phase1-baseline/README.md).
Kịch bản ở đây đo ứng dụng sau khi tích hợp Cache-Aside và phương án đọc đơn
được chọn. Kết quả cục bộ mô tả năng lực trên máy chạy, với ứng dụng, MySQL
và trình phát tải cùng chia sẻ tài nguyên. Bộ chạy cố định logging ở chế
độ thông thường để biến DEBUG của môi trường không ảnh hưởng phép đo.

Khởi tạo một database benchmark bằng schema và seed của cùng bản JAR, rồi
nạp thêm `python3 benchmarks/read-perf/seed.py` qua MySQL client. Seed bổ sung
dữ liệu để đạt 1.000 món, 5.000 người dùng và 50.000 đơn. Bản dùng Redis
cần một instance Redis cho cache, mặc định tại `localhost:6379`. Chạy ứng
dụng và đo:

```sh
BYTEME_BASE_URL=http://127.0.0.1:18080 node benchmarks/read-perf/run.mjs > local-results.jsonl
```

Mỗi kịch bản chạy ở 50, 200 và 500 VU, ba lần mỗi mức. Mỗi lượt làm nóng
5 giây rồi gửi tải trong 15 giây. Biến `BYTEME_VUS`, `BYTEME_REPEATS`,
`BYTEME_WARM_SECONDS`, `BYTEME_DURATION_SECONDS`, `BYTEME_COOLDOWN_SECONDS`
và `BYTEME_SCENARIOS` cho phép điều chỉnh. Để đo một kịch bản độc lập ở
500 VU, đặt `BYTEME_SCENARIOS=browse BYTEME_VUS=500 BYTEME_COOLDOWN_SECONDS=15`.
Dùng ứng dụng khởi động mới khi chuyển sang `employee-queue`. Kịch bản Node.js chạy mô hình tải vòng kín với một request
đang xử lý cho mỗi VU, tái sử dụng kết nối HTTP và đăng nhập trước lúc đo.
Hai kịch bản báo P95, RPS thành công, tỷ lệ lỗi và phân bố status. Với kết
quả tổng hợp, lấy trung vị của chỉ số từ ba lượt đã lưu.

Thử nghiệm FULLTEXT tạo một bảng sao tách biệt trong DB benchmark, ghi số
kết quả và kế hoạch thực thi của từng truy vấn, rồi dọn bảng sao. Chạy
`MYSQL_PWD=<mật-khẩu-db-thử> python3 benchmarks/read-perf/search-comparison.py`.
Tùy chỉnh kết nối bằng `BYTEME_DB_HOST`, `BYTEME_DB_PORT`, `BYTEME_DB_USER`
và `BYTEME_DB_NAME`. API chính tiếp tục dùng LIKE.

## Đổi cấu hình cho phép đo Kaggle

Với cùng JAR và database, dùng `BYTEME_ORDERS_CQRS_ENABLED=true` để bật mô
hình đọc riêng. Tắt flag để dùng Batch Fetching. Để cô lập hiệu ứng runtime,
đổi riêng `SPRING_THREADS_VIRTUAL_ENABLED` khi pool ở 50, sau đó giữ chế độ
thread đã chọn và đo các mức `SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE`
10, 20 và 50. Giữ `SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE=10` cho phép đo này.

Script `bash benchmarks/read-perf/run-application.sh` dùng các biến tương
tự và chạy JAR với heap 512 MiB–2 GiB trên localhost. Đây là tham số của
script benchmark. Ứng dụng chạy thông thường dùng cấu hình runtime hiện có.
`order-plans.sql` chạy `EXPLAIN ANALYZE` trên cùng dữ liệu, với bảng tạm
đại diện cho index pha 1 và bảng đang có hai index mới.

Để đo riêng bộ lọc hàng đợi nhân viên, đặt `BYTEME_SCENARIOS=employee-queue`
và `BYTEME_ORDER_FILTER=queue`, `pending`, `delivery` hoặc `completed`.
Mặc định `mixed` luân phiên cả bốn bộ lọc.
