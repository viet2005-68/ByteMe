# Benchmark luồng ghi (không gồm Flash Sale)

Build `./mvnw -DskipTests package`, sau đó chạy
`BYTEME_K6=/path/to/k6 BYTEME_WRITE_OUT=benchmarks/results/<thư-mục-mới> benchmarks/write-full/run.sh`.
Cần Docker, Java 21, k6, Python 3, OpenSSL và curl. Script dùng MySQL 8.4,
Redis 7.4, tạo database riêng và xóa container khi kết thúc; cổng ứng dụng
18080 phải trống. Không dùng database đang tồn tại. Tải tối đa 50 VU, 18 giây
mỗi lượt, ba lượt/kịch bản. Có thể đổi `BYTEME_VU_SCALE`, `BYTEME_TIME_SCALE`,
`BYTEME_REPS`, `BYTEME_JAR` và `BYTEME_K6`. `benchmarks/write-full/summarize.py`
tổng hợp P95 trung vị và kiểm tra tồn kho.

Các lượt: cart (thêm/sửa/xóa), hot (checkout cùng món), distributed (checkout
8 món), stock (50 suất), lifecycle (hủy hoặc hoàn tất), race (hai yêu cầu hủy
hoặc hủy/xác nhận), admin (đồng thời sửa giá và checkout). Mỗi VU dùng khách
riêng. Mỗi lượt reset seed, cache và tồn kho; SQL sau lượt đối chiếu tồn đầu
với tồn cuối cộng số lượng trong đơn chưa hủy. Race yêu cầu đúng một kết quả
200 và một 409. Stock chấp nhận 409 `INSUFFICIENT_STOCK`; admin chấp nhận 409
khi xung đột phiên bản. Những 409 này là kết quả mong đợi, không tính là lỗi
HTTP của k6; kiểm tra khác được ghi trong `checks` và `write_invalid_outcomes`.
SQL còn kiểm tra giá snapshot của workload admin chỉ thuộc giá có thể xảy ra.

Tải ramp lên/xuống, không phải tải cố định; các kết quả là local, không đại diện
cho production. Bộ tải tắt worker thông báo và báo cáo để cô lập luồng ghi;
kiểm tra phục hồi worker và các kiểm thử đồng thời chạy riêng bằng Testcontainers.
Không đo Flash Sale hoặc gián đoạn broker trong bộ tải này.

`BYTEME_WRITE_MODES='hot distributed hot-keyed'` chỉ chạy các kịch bản được
chọn. `hot-keyed` cấp khóa duy nhất cho mỗi lần checkout. Runner lưu chênh
lệch số lần/thời gian chờ khóa InnoDB và bộ đếm transaction Performance Schema;
`python3 benchmarks/write-full/lock-summary.py <thư-mục-kết-quả>` tổng hợp.
Các số MySQL là toàn instance, gồm cả setup và thêm giỏ, không chỉ checkout.

Backend xuất timer `byteme.checkout.stock.statement` cho thời gian câu trừ kho
và `byteme.checkout.first.lock.held` từ khi câu trừ kho đầu trả kết quả đến
khi transaction hoàn tất. Dùng `telemetry-summary.py <thư-mục-kết-quả>` để lấy
trung bình từng lượt; đây không phải thời gian khóa được cấp/nhả chính xác tại
MySQL và không phải P95.

Để kiểm tra 500 khách khác nhau cùng gửi một lần checkout mua món #1 chỉ còn
50 suất, dùng `BYTEME_WRITE_MODES=storm BYTEME_VU_SCALE=1`. Script chuẩn bị
500 giỏ trước, rồi chạy 500 VU mỗi VU đúng một lần. Các ngưỡng kỳ vọng 50 đơn,
450 `INSUFFICIENT_STOCK` và không lỗi kỹ thuật; nếu xuất hiện `503` hoặc
`CONCURRENT_UPDATE`, k6 trả exit 99 và summary check trả lỗi. Script vẫn lưu
SQL tồn kho, số khách còn giỏ và số đơn trùng trước khi dọn container.

Kịch bản `storm` hiện gửi thêm ba luồng đọc tìm kiếm trong 5 giây để quan sát
ảnh hưởng lên API đọc; số liệu này được ghi ở `browse_during_checkout_duration`
và `browse_during_checkout_errors`. Lần thử gốc không có luồng đọc, nên không
so sánh trực tiếp số đó với lượt cũ.

`BYTEME_WRITE_MODES=thousand10 BYTEME_VU_SCALE=2` dựng sẵn 1.000 giỏ, mỗi giỏ
10 món khác nhau chọn xác định từ 17 món ACTIVE, rồi gửi 1.000 checkout gần
đồng thời. Tồn ban đầu của mỗi món là 10.000. Phần setup dùng SQL, nên kịch
bản đo POST checkout chứ không đo tốc độ thêm 10.000 món vào giỏ. Kết quả
`.verification.tsv` đối chiếu đơn, giỏ, trùng đơn và toàn bộ tồn kho.

Dùng `BYTEME_REQUEST_TIMEOUT=90s` để đặt timeout HTTP cho workload
`thousand10` khi thử hàng chờ dài; mặc định 30 giây. Timeout client phải được
công bố cùng kết quả vì có thể ảnh hưởng việc nhận kết quả sau khi server đã
xử lý xong.
