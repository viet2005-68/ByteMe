# Checkout admission: 500 khách và tải đọc — 12/12/2026

Cùng host 12 CPU logic, 7,4 GiB RAM, MySQL 8.4.13, Redis 7.4, Java 21,
JVM 512 MiB–2 GiB, virtual threads, Hikari 50 kết nối và timeout 3 giây.
Backend, DB và k6 cùng chia sẻ máy. Worker thông báo/báo cáo, Flash Sale tắt;
rate limit login được nới cho setup. Mỗi lượt reset schema data/cache, 500
khách riêng có giỏ 1 suất, kho đúng 50. Sau setup 500 VU gửi một checkout mỗi
người, đồng thời 3 VU lặp GET `/api/foods/search?q=pho` trong 5 giây. Không
retry checkout, không gửi Idempotency-Key. Các VU gửi gần đồng thời chứ không
đồng bộ tuyệt đối tại mạng.

Trước: không có admission. Sau: giới hạn 32 checkout đồng thời, tối đa 500
request chờ 4 giây, trả 503 CHECKOUT_BUSY + Retry-After 1 khi từ chối. Giới
hạn tính theo từng backend và nằm trước transaction. Ba lượt trước chạy trước
ba lượt sau, cùng máy nhưng không xen kẽ; số mẫu ít và chịu ảnh hưởng JIT,
cache và tài nguyên nền. Một số code cấu trúc exception được chuyển sang
package `common` sau phép đo, không thay đổi chính sách đã đo.

| Bản/lượt | 201 | 409 hết kho | 503 pool DB | 503 admission | Lỗi khác | P95 201 (ms) | P95 409 (ms) | P95 đọc (ms) | Lỗi đọc |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Trước 1 | 50 | 446 | 4 | 0 | 0 | 1.705 | 3.004 | 1.747 | 0 |
| Trước 2 | 50 | 450 | 0 | 0 | 0 | 951 | 2.376 | 854 | 0 |
| Trước 3 | 50 | 450 | 0 | 0 | 0 | 910 | 2.705 | 1.056 | 0 |
| Sau 1 | 50 | 449 | 0 | 1 | 0 | 1.595 | 4.535 | 87 | 0 |
| Sau 2 | 50 | 450 | 0 | 0 | 0 | 893 | 2.582 | 45 | 0 |
| Sau 3 | 50 | 450 | 0 | 0 | 0 | 758 | 1.855 | 12 | 0 |

Mỗi lượt: đúng 500 checkout, 50 đơn, tồn kho 0, 450 khách còn món trong giỏ,
không khách nào có đơn trùng hoặc vừa có đơn vừa còn món. Đây là đối chiếu tổng
hợp sau tải, không đối chiếu từng mã HTTP với từng người. Không thấy 409
CONCURRENT_UPDATE hay lỗi khác. 409 hết kho là kết quả nghiệp vụ mong đợi.

Hikari ghi nhận 4 timeout trong lượt trước đầu tiên và 0 ở các lượt sau; log
server bản trước có lỗi không lấy được kết nối, bản sau không có. P95 GET đọc
là trung vị của từng lượt và chỉ đo 3 VU trong 5 giây; không đảm bảo mọi API
khác hay mọi workload được bảo vệ. P95 hết hàng ở lượt sau đầu tiên tăng lên
4,54 giây vì có thời gian chờ trước transaction. Có 1 checkout bị từ chối chủ
động, cần retry; admission không đảm bảo mọi request đều hết 503. P95 gồm các
response thành công/hết kho riêng, không gộp với 503. Bản trước/sau mỗi lần chỉ
một lượt P95 theo từng trường hợp; lấy trung vị các lượt chỉ để tóm tắt.

File JSON, snapshot tồn kho, Prometheus và mã exit nằm tại
`../checkout-admission-before/raw/` và `../checkout-admission-after/raw/`.
Các lượt có 503 có exit 99 vì ngưỡng kịch bản yêu cầu không lỗi kỹ thuật. Lệnh
chạy dùng `BYTEME_WRITE_MODES=storm BYTEME_VU_SCALE=1 BYTEME_REPS=3` và k6
`kaggle/k6/checkout-contention-500.js`. Các log `.log` bị gitignore. Cần thêm
lượt ghép cặp, tải ổn định, retry theo Retry-After và thử nhiều cấu hình/pod
trước khi suy rộng production.

Sau khi chuyển exception sang package `common`, chạy thêm một lượt xác nhận
với bản build cuối: 50 đơn, 450 hết hàng, không 503, P95 GET đọc 33 ms và
không có timeout pool. Chi tiết tại `../checkout-admission-final/README.md`.
