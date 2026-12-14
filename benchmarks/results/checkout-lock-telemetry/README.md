# Telemetry checkout trên MySQL — 12/12/2026

Bản có Idempotency-Key và metric thời gian khóa, jar SHA-256
`fed8518488e8f25a6905c4418872c3d7ad3c49df7323f3dd614a3a2b7db1202e`.
Chạy cùng máy 12 CPU logic, 7,4 GiB RAM, MySQL 8.4, Redis 7.4 và Java 21;
ứng dụng, database và k6 chia sẻ tài nguyên. Mỗi kịch bản ba lượt với seed mới,
tối đa 50 VU, ramp 18 giây; thứ tự cố định `hot`, `distributed`, `hot-keyed`.
Các giá trị là trung vị ba giá trị từng lượt.

| Workload | P95 checkout (ms) | Trung bình câu trừ kho (ms) | Trung bình sau câu trừ kho đầu tiên đến khi transaction hoàn tất (ms) |
|---|---:|---:|---:|
| Cùng món, không header | 245,55 | 82,49 | 7,47 |
| Chia 8 món, không header | 56,93 | 6,81 | 11,21 |
| Cùng món, khóa duy nhất | 298,41 | 90,78 | 8,39 |

Câu trừ kho gồm thời gian chờ khóa, thực thi và round trip JDBC; không phải
thời gian chờ khóa thuần. Metric sau câu đầu bắt đầu khi JDBC trả kết quả và
kết thúc ở `afterCompletion`, gồm commit/rollback và callback; nó xấp xỉ khoảng
còn giữ khóa sau câu đầu, không phải phép đo chính xác từ lúc MySQL cấp đến
lúc nhả khóa. Mỗi giao dịch trong workload mua một món; với giỏ nhiều món khoảng
này còn gồm thời gian chờ các món tiếp theo. Kết quả này cho thấy nên ưu tiên
phân tích hàng đợi/cạnh tranh kho, chưa chứng minh được cách rút ngắn an toàn.

MySQL global trung vị: cùng món 63,89 ms/lần chờ, chia món 11,27 ms/lần;
đây là toàn instance trong lúc chạy, gồm setup và thêm giỏ. Toàn bộ checks và
đối chiếu tồn kho pass trong chín lượt. `hot-keyed` luôn dùng khóa mới nên
không đo độ trễ replay. Worker thông báo/báo cáo và Flash Sale tắt.

Số liệu k6, metrics Prometheus và counters MySQL nằm trong `raw/`. Tính lại:

```sh
python3 benchmarks/write-full/summarize.py benchmarks/results/checkout-lock-telemetry
python3 benchmarks/write-full/lock-summary.py benchmarks/results/checkout-lock-telemetry
python3 benchmarks/write-full/telemetry-summary.py benchmarks/results/checkout-lock-telemetry
```
