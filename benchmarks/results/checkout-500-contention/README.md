# 500 khách cùng checkout một món — 12/12/2026

Kiểm tra trên build hiện tại với MySQL 8.4, Redis 7.4 và ứng dụng trong môi
trường cục bộ; mọi thành phần dùng chung host 12 CPU logic, 7,4 GiB RAM. JVM
512 MiB–2 GiB, virtual threads mặc định, Hikari tối đa 50 kết nối và timeout
3 giây. Tắt worker thông báo/báo cáo và Flash Sale, nới rate limit login để
không ảnh hưởng phép đo. Không có `Idempotency-Key` trong các request đặt đơn.

Mỗi lượt nạp seed mới, chuẩn bị sẵn 500 khách khác nhau, mỗi giỏ có 1 suất
food #1, kho món đó đúng 50. Sau setup, k6 chạy `per-vu-iterations` với 500
VU, mỗi VU gửi đúng một `POST /api/orders` gần đồng thời; không tự retry. Các
VU được scheduler khởi chạy song song, không khẳng định mọi packet đến đúng
cùng một thời điểm. Kịch bản và runner: `kaggle/k6/checkout-contention-500.js`
và `benchmarks/write-full/run.sh`; `VU_SCALE=1` để setup đủ 500 token.

| Lượt | 201 tạo đơn | 409 hết kho | 503 | 409 xung đột khóa | Lỗi khác | P95 của 201 |
|---|---:|---:|---:|---:|---:|---:|
| 1 | 50 | 433 | 17 | 0 | 0 | 1.429 ms |
| 2 | 50 | 450 | 0 | 0 | 0 | 1.070 ms |
| 3 | 50 | 450 | 0 | 0 | 0 | 975 ms |
| 4, kiểm tra thêm giỏ | 50 | 443 | 7 | 0 | 0 | 1.804 ms |

Mỗi lượt đều có đúng 500 lần thử và DB ghi 50 đơn của nhóm khách benchmark,
tồn còn 0, đối chiếu tồn đầu = tồn cuối + số lượng trong đơn chưa hủy. Không
quan sát bán vượt kho. Các 409 `INSUFFICIENT_STOCK` là kết quả nghiệp vụ mong
đợi; 503 là lỗi quá tải, không gộp vào kết quả hết hàng. Log server của lượt 1
và 4 ghi Hikari hết kết nối sau 3 giây; không thấy log deadlock hoặc hết thời
gian chờ khóa MySQL trong bốn lượt. Lượt 2 và 3 không gặp 503, nên kết quả
phụ thuộc thứ tự xử lý và tải máy.

Ở lượt 4, SQL sau tải cho thấy 450 khách còn món trong giỏ, 0 khách có nhiều
hơn một đơn và 0 khách vừa có đơn vừa còn món trong giỏ. Không có đối chiếu
từng mã phản hồi với từng khách trong SQL, và kiểm tra bổ sung này không chạy
ở ba lượt đầu. Không kiểm tra hành vi retry, idempotency hoặc crash trong phép
đo. `raw/*.json` là summary k6; file `.exit` bằng 99 tại lượt 1/4 vì các
ngưỡng kỳ vọng không có 503 không đạt. Log text bị gitignore; snapshot SQL và
kết quả JSON được lưu. Đây là thử nghiệm ngắn trên một máy, không phải đánh giá
độ bền dài hạn hay cam kết production.
