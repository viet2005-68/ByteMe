# Benchmark cục bộ — 12/12/2026

Chạy từ mã làm việc gồm bản sửa khóa trạng thái đơn. MySQL 8.4.13 và Redis
7.4 trong container, Java 21, k6, Node 20; ứng dụng và tải chạy cùng máy
12 CPU logic, RAM 7,4 GiB. Heap JVM 512 MiB–2 GiB. Worker Flash Sale, thông
báo và báo cáo tắt. Login rate limit được nâng để đo; các thiết lập khác giữ
mặc định. Đây không phải môi trường Kaggle hay production.

Phần k6 dùng `VU_SCALE=0.2`, `TIME_SCALE=0.2` (tối đa 100 VU, 36 giây/lượt),
3 lượt/kịch bản. Cùng tiến trình, database và cache giữa các lượt; thứ tự chạy
cố định nên không coi chúng là các phép thử độc lập. Seed cơ sở và 2.000 khách
benchmark. Token khách lấy trong setup, kịch bản mixed đăng nhập trong vòng lặp.
Phần đọc chạy sau bằng tiến trình/database riêng, 50.000 đơn và 1.000 món,
50 và 100 VU, 3 lượt/kịch bản, làm nóng 5 giây và đo 15 giây. Hai phần dùng
cùng cấu hình của `benchmarks/full-suite/run.sh`; phần đọc chạy riêng sau khi
script chạy k6 bị gián đoạn tại bước chuyển, không chạy k6 lại. Số dưới là
trung vị của ba giá trị P95 hoặc tỷ lệ lỗi mỗi lượt, không phải P95 gộp.

| Luồng | P95 (ms) | Lỗi HTTP trung vị |
|---|---:|---:|
| Browse: danh sách / tìm kiếm / chi tiết / giỏ | 16 / 21 / 15 / 27 | 0% |
| Checkout: thêm giỏ / đặt đơn, món hot | 383 / 544 | 0% |
| Vòng đời: hủy / xác nhận / xử lý / hoàn tất | 426 / 159 / 176 / 143 | 0% |
| Login nhiều tài khoản | 1104 | 2,07% |
| Hàng đợi nhân viên, 50 VU | 2093 | 0% |
| Hàng đợi nhân viên, 100 VU | 2739 | 0% |

Login nhiều tài khoản từng lượt: 13,83%, 0,16%, 2,07% lỗi HTTP; P95 lần lượt
1182, 554, 1104 ms. Bộ đếm rate limit được nới, nhưng chưa ghi phân bố mã
HTTP nên chưa thể khẳng định tất cả lỗi là `LOGIN_BUSY`. Cache thông tin xác
thực dùng TTL 5 phút và được giữ qua các lượt, ảnh hưởng đến tỷ lệ cache hit.
Snapshot Prometheus lấy trong lượt mixed thứ ba, không phải số đo riêng một
lượt: 3.032 cache miss, 34.997 cache hit và 0 timeout kết nối Hikari tại thời
điểm lấy snapshot. Số này tích lũy từ lúc ứng dụng khởi động.

Hàng đợi hỗn hợp bốn bộ lọc, với 50.000 đơn: 64,54 request thành công/s ở
50 VU và 67,73 ở 100 VU (trung vị). P95 2–3 giây là dấu hiệu bão hòa, nhưng
chưa chứng minh truy vấn nào gây ra phần lớn độ trễ. Kết quả SQL trước đây
trong `benchmarks/results/phase2-employee-queue/README.md` cho thấy COUNT và
phân phối trạng thái đáng khảo sát. Cần đo từng bộ lọc, `EXPLAIN ANALYZE`,
thời gian lấy trang/COUNT, chờ kết nối và CPU trước khi thay đổi.

Kịch bản checkout cho mọi VU mua cùng food ID 1, cố ý tạo tranh chấp; hủy cũng
hoàn kho cùng món này. Không suy rộng số này cho giỏ đa dạng. P95 mức tải tăng
rồi giảm trong cùng lượt, không phải tải ổn định tại 100 VU. Benchmark chưa đo
đăng ký, quản trị món, Flash Sale, thông báo, báo cáo và RabbitMQ. Không dùng
nó để kết luận về toàn bộ API hoặc công suất production.

Số liệu thô ở `raw/*.json`, `raw/*.exit`, `read-results.jsonl`; lệnh tổng hợp:
`python3 benchmarks/full-suite/summarize.py benchmarks/results/full-suite-local`.
