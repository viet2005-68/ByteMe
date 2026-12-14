# Đo luồng ghi không gồm Flash Sale — 12/12/2026

Chạy `benchmarks/write-full/run.sh` với build từ `bcac410d` (SHA-256 jar
`62466c3b61ab1deafdd956cd3d194c578c5f28dcdc1aca4f199b0d61a9ae1288`),
MySQL 8.4.13 và Redis 7.4 trong Docker, Java 21, k6 2.3, cùng host 12 CPU
logic và 7,4 GiB RAM. Backend, database và k6 dùng chung tài nguyên; không giới
hạn CPU và có thể bị ảnh hưởng bởi tiến trình khác. JVM heap 512 MiB–2 GiB,
virtual threads mặc định, Hikari tối đa 50. Rate limit đăng nhập được nới; token
lấy trong setup. RabbitMQ, worker thông báo/báo cáo và Flash Sale tắt khi đo tải.

Bảy kịch bản, mỗi kịch bản ba lượt, mỗi lượt seed mới; tối đa 50 VU, kịch bản
tăng rồi giảm tải trong 18 giây, không phải 50 VU cố định. P95 trong bảng là
trung vị của ba giá trị P95 từng lượt; rate do k6 báo, bao gồm thời gian chạy
của k6, không phải công suất ổn định hay cam kết production.

| Kịch bản | P95 theo bước (ms) | Kết quả |
|---|---|---|
| Giỏ thêm/sửa/xóa | 47 / 44 / 34 | Không có check lỗi |
| Checkout cùng món | thêm 144, đặt 230 | 1.496 đơn thành công/lượt trung vị; k6 77,17 đơn/s |
| Checkout phân bố 8 món | thêm 42, đặt 49 | 2.475 đơn thành công/lượt trung vị; k6 135,88 đơn/s |
| Tranh 50 suất | đặt 60 | Mỗi lượt đúng 50 suất được mua, kho về 0 |
| Vòng đời đơn | đặt 251, hủy 257, xác nhận 16, xử lý 18, hoàn tất 19 | Không có check lỗi |
| Hai hủy hoặc hủy/xác nhận đồng thời | đặt 338, hủy 85, xác nhận 70 | 3.297 cặp, mỗi cặp đúng một 200 và một 409 |
| Admin sửa giá đồng thời checkout | đặt 255, sửa giá 203 | Không có snapshot giá ngoài 65.000/66.000 VND |

Lượt stock cố ý tiếp tục gửi checkout sau khi hết hàng: 2.185, 2.520, 2.601
phản hồi 409 `INSUFFICIENT_STOCK` theo từng lượt được xem là **đúng**, không
phải lỗi. P95 đặt 60 ms gồm cả các phản hồi hết hàng, không đại diện riêng
cho giao dịch thành công. 409 tranh trạng thái và xung đột phiên bản admin cũng
là kết quả mong đợi; số liệu P95 cho các bước đó gồm cả 200 và 409.

Cả 21 lượt đều có 0 check lỗi và invariant tồn kho đạt: với từng món, tồn cuối
cộng số lượng thuộc đơn chưa hủy bằng tồn đầu; số lượng âm và giá snapshot sai
đều không phát hiện. Trong kịch bản giỏ, API được kiểm tra thêm/sửa/xóa; test
MySQL độc lập kiểm tra thêm món cùng lúc checkout không bị mất. Giá ghi trong
snapshot được so với hai giá do workload cho phép; điều này không chứng minh
mối tương quan chính xác với thứ tự commit của từng lần đổi giá.

Tám test Testcontainers riêng pass, gồm tranh 60 người mua 50 suất, hủy kép,
hủy/xác nhận, thêm giỏ lúc checkout, admin ghi stock cũ sau checkout, và dừng
worker thông báo rồi chạy lại với replay. Test recovery chọn đúng phương thức
`orderStatusCommitsWhileNotificationWorkerIsStoppedAndReplayKeepsOneInboxEntry`
trong `FlashSaleIntegrationTest`; phương thức đó chỉ thay đổi trạng thái đơn,
không tạo hoặc mua Flash Sale. Đây là kiểm thử chức năng, không phải phép đo
hiệu năng phục hồi hay mô phỏng broker ngừng. Không khẳng định không còn mọi
race condition từ các test và tải trên.

Kết quả thô ở `raw/*.json`, `raw/*.stock.tsv`, `raw/*.invariant.json`,
`raw/*.exit`; `summary.txt` được sinh bởi `benchmarks/write-full/summarize.py`.
Lệnh test:

```sh
./mvnw -o test '-Dtest=StockConcurrencyTest,CancelConcurrencyTest,CartCheckoutConcurrencyTest,OrderTransitionConcurrencyTest,FoodVersionConcurrencyTest,FlashSaleIntegrationTest#orderStatusCommitsWhileNotificationWorkerIsStoppedAndReplayKeepsOneInboxEntry'
```
