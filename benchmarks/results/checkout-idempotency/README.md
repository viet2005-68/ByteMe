# Checkout: idempotency và chờ khóa — 12/12/2026

Đo trên cùng máy cục bộ 12 CPU logic, 7,4 GiB RAM, Java 21, MySQL 8.4,
Redis 7.4 và k6; các tiến trình dùng chung tài nguyên. Cả hai dùng cùng schema
mới (có bảng V8), seed mới từng lượt, 50 VU tối đa theo ramp 18 giây, mỗi
kịch bản ba lượt. Bản trước là HEAD `bcac410d` (jar SHA-256
`83c2a11afb93ee072ee7ef779a989d0eabdd4c4b9dfdd8004120607517fd4380`); bản
sau có Idempotency-Key, trước khi bổ sung metric giữ khóa (jar SHA-256
`6348407358e1488c2adc019a470a1a682c49f66846000c4122e3952df930ecc6`).
Bản trước chạy toàn bộ ba lượt trước bản sau; không xen kẽ, có thể bị ảnh
hưởng bởi cache, JIT và tải nền. Không coi là benchmark production.

| Kịch bản | P95 checkout (ms) | Checkout/s theo k6 | Chờ khóa trung bình (ms) | Transaction trung bình (ms) |
|---|---:|---:|---:|---:|
| Trước: cùng món | 333,32 | 63,70 | 90,64 | 99,84 |
| Sau: cùng món, không header | 247,49 | 78,78 | 64,52 | 70,56 |
| Sau: cùng món, khóa duy nhất cho mỗi checkout | 277,10 | 76,49 | 69,33 | 75,92 |
| Trước: chia 8 món | 66,32 | 121,95 | 11,41 | 24,47 |
| Sau: chia 8 món, không header | 88,05 | 122,60 | 15,97 | 26,30 |

Các ô là trung vị ba giá trị từng lượt. P95 checkout của `hot-keyed` là lần
đầu với khóa mới, không phải replay. Không có kiểm tra lỗi và số tồn kho khớp
ở mọi lượt. Lượng 409 không mong đợi được tính là check lỗi. Rate k6 chịu ảnh
hưởng thời gian setup và ramp.

Chờ khóa là `ΔInnodb_row_lock_time / ΔInnodb_row_lock_waits` (MySQL tổng hợp,
mili giây cho mỗi lần chờ được ghi nhận). Transaction là
`ΔSUM_TIMER_WAIT / ΔCOUNT_STAR` trong Performance Schema. Các số là trung bình
trên toàn bộ instance MySQL trong khoảng k6, bao gồm đăng nhập setup, thêm giỏ
và checkout, **không phải** P95 của riêng transaction checkout hoặc thời gian
chính xác giữ khóa. Không suy ra mọi chờ khóa đến từ cùng một câu SQL.

Không có thay đổi tối ưu khóa ở bản sau: đường checkout không header giữ nguyên.
Vì vậy các chênh lệch trước/sau của đường không header không chứng minh tăng
tốc. Chờ khóa cao hơn ở kịch bản một món là dấu hiệu cần phân tích tiếp; không
bỏ hoặc nới khóa khi chưa chứng minh nhất quán. Idempotency thêm hai thao tác
DB cho lần tạo có khóa; khóa được giữ vô thời hạn cho đến khi có chính sách lưu
trữ khác. Kết quả load không đo riêng tỷ lệ replay.

Số thô lần lượt ở `../checkout-idempotency-baseline/raw/` và
`../checkout-idempotency-after/raw/`. `benchmarks/write-full/lock-summary.py`
đọc các file `.locks-*.tsv` và `.transactions-*.tsv`; `summarize.py` kiểm tra
checks và tồn kho. Kịch bản tắt worker thông báo/báo cáo và không đo Flash Sale.
