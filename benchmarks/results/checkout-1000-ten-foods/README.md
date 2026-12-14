# 1.000 khách checkout 10 món khác nhau — 13/12/2026

Build từ `58c0842` (nhánh `perf/order-list-count`), Java 21, MySQL 8.4.13,
Redis 7.4, k6 trên cùng host 12 CPU logic, RAM 7,4 GiB. JVM 512 MiB–2 GiB,
virtual threads; Hikari tối đa 50 kết nối, timeout 3 giây. Admission mặc định
32 checkout đồng thời, tối đa 500 chờ 4 giây. Tắt worker thông báo/báo cáo và
Flash Sale; nới rate limit login cho setup.

Mỗi lượt nạp lại seed. Có 17 món ACTIVE, mỗi món có 10.000 suất, đủ để toàn
bộ khách thành công ngay cả khi mọi người chọn trùng cùng món. Tạo sẵn bằng
SQL 1.000 giỏ cho khách 1001–2000; mỗi giỏ có 10 món *khác nhau*, mỗi món số
lượng 1. Chọn 10 món từ 17 theo thứ tự CRC32 theo khách/món: có thay đổi giữa
khách, xác định được khi chạy lại, không khẳng định là phân phối người dùng thực.
Giỏ được dựng bằng SQL để cô lập POST checkout; không đo 10.000 lần thêm giỏ.
Đăng nhập 1.000 khách ở setup, sau đó k6 chạy 1.000 VU, mỗi VU gửi một lần
`POST /api/orders` gần đồng thời; không có Idempotency-Key, không tự retry.
Không khẳng định 1.000 gói tin đến cùng một thời điểm.

| Lượt | 201 | 503 CHECKOUT_BUSY | 503 tài nguyên DB | 409 xung đột | 409 hết kho | Lỗi khác | P95 của 201 |
|---|---:|---:|---:|---:|---:|---:|---:|
| 1 | 84 | 916 | 0 | 0 | 0 | 0 | 6.726 ms |
| 2 | 107 | 893 | 0 | 0 | 0 | 0 | 5.914 ms |
| 3 | 129 | 871 | 0 | 0 | 0 | 0 | 5.241 ms |

Mỗi lượt ghi đúng 1.000 lần thử; 503 chiếm lần lượt 91,6%, 89,3%, 87,1%
checkout lần đầu. Đây là `CHECKOUT_BUSY` do admission từ chối khi đầy hoặc hết
thời gian chờ; kịch bản không phân biệt hai nguyên nhân đó. Không thấy timeout
pool Hikari trong Prometheus, và log không có deadlock, timeout khóa hay lỗi
không lấy được kết nối. Điều này không nghĩa hệ thống phục vụ được tất cả
người dùng: workload một lần không retry bị từ chối rất nhiều.

Đối chiếu MySQL sau mỗi lượt: số đơn bằng số HTTP 201, mỗi đơn đúng 10 dòng và
10 suất; giỏ còn lại lần lượt 916, 893, 871, mỗi giỏ còn đủ 10 món; 0 khách
có nhiều đơn, 0 khách vừa có đơn vừa còn giỏ. Tồn kho của cả 17 món khớp tồn
đầu trừ số lượng trong các đơn chưa hủy; 0 tồn âm hoặc sai lệch. Kiểm tra này
là đối chiếu tổng hợp, không ghép từng phản hồi với từng khách.

Ba lượt chạy theo thứ tự, dùng chung JVM/cache giữa lượt và nạp lại dữ liệu;
không phải phép đo lặp độc lập hay benchmark production. `checkout_success_duration`
chỉ tính request 201, không gộp login setup hay 503. K6 tổng `http_req_failed`
có tính cả 1.000 request login setup nên không dùng nó làm tỷ lệ lỗi checkout;
các counter `checkout_*` chỉ tính 1.000 POST đặt đơn. K6 exit 99 vì các ngưỡng
mong đợi 1.000 thành công/0 lỗi không đạt; runner exit 1 là kết quả thất bại
của phép kiểm, không phải benchmark bị gián đoạn. Không đo retry, idempotency
hoặc phục hồi khi client timeout.

Số liệu ở `raw/*.json`, `raw/*.verification.tsv`, `raw/*.stock.tsv` và
`raw/*.prometheus-after`. Chạy lại:

```sh
BYTEME_WRITE_OUT=benchmarks/results/<thư-mục-mới> BYTEME_WRITE_MODES=thousand10 \
BYTEME_REPS=3 BYTEME_VU_SCALE=2 BYTEME_TIME_SCALE=1 BYTEME_K6=/path/to/k6 \
benchmarks/write-full/run.sh
```
