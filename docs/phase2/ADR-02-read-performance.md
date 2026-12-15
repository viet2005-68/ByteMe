# ADR-02 — Hiệu năng luồng đọc ByteMe

## Phạm vi và mục tiêu

Người 2 tối ưu thực đơn, đọc giỏ hàng và danh sách đơn trên một backend
Spring Boot dùng MySQL. Mục tiêu là P95 dưới 500 ms cho `browse` và
`employee-queue` ở 500 VU với tỷ lệ lỗi dưới 1%. Việc xác nhận cải thiện
trước/sau dùng cùng seed, kịch bản và cấu hình Kaggle CPU. Baseline lịch sử
có P95 khoảng 8,56 giây từ kịch bản trộn đọc và đăng nhập. Số đo đó chỉ
dùng để mô tả hiện trạng của lần chạy cũ.

- [Baseline pha 1 trên Kaggle](../../kaggle/results/phase1-baseline/README.md)
- [Kịch bản benchmark và tham số chạy](../../benchmarks/read-perf/README.md)
- [Kết quả thực tế trên Studio](../../benchmarks/results/phase2-read-perf/README.md)

## Cache-Aside cho thực đơn

Các instance dùng chung Redis cho danh sách theo danh mục và chi tiết
theo mã món. Cache miss tải từ MySQL và lưu kết quả trong 3 giây. Redis
lưu JSON theo kiểu DTO và dùng prefix riêng cho thực đơn ByteMe. Khi
admin thay đổi món, listener sau commit xóa chi tiết món, danh sách `all`
và danh sách của danh mục cũ và mới. Với các danh sách phân trang, Redis
quét theo mẫu khóa từng danh mục bị ảnh hưởng để xóa mọi trang tương ứng.
Rollback giữ cache đã có. Nếu Redis gặp lỗi, backend ghi cảnh báo và phục vụ thực đơn từ
MySQL. Checkout xác thực tồn kho trực tiếp từ MySQL.

Các số tải Studio đã lưu trước khi chuyển sang Redis dùng Caffeine trên
một instance. Chúng là kết quả của cấu hình cũ.

## Batch Fetching và CQRS dùng chung MySQL

Luồng đọc cũ phát sinh Chatty I/O khi Hibernate tải chi tiết riêng cho từng đơn.
Batch Fetching dùng kích thước 32 cho collection chi tiết. Giỏ hàng đọc
bằng fetch join riêng để lấy giỏ và dòng giỏ trong một truy vấn, sau đó
nạp thông tin món theo nhóm. Các thao tác ghi dùng các đường truy vấn hiện có.

Biến thể CQRS đọc một trang header theo quyền và bộ lọc, lấy snapshot
chi tiết theo nhóm ID rồi đếm tổng. Hai cách dùng cùng công thức tính tiền
từ snapshot và cùng thứ tự trả kết quả. Test MySQL kiểm tra quyền, thứ tự
khi trùng thời điểm tạo, bộ lọc, trang rỗng và giới hạn số câu SQL. Bật biến
thể bằng `BYTEME_ORDERS_CQRS_ENABLED=true`.

Batch Fetching là mặc định trong lúc chờ phép đo ghép cặp trên Kaggle.
Chỉ chọn CQRS nếu P95 thấp hơn Batch Fetching trong cả ba cặp lượt đo và
giữ RPS thành công cùng tỷ lệ lỗi ít nhất ngang bản đối chứng.

Hai index ghép hỗ trợ truy vấn lọc một trạng thái và lịch sử theo người dùng.
Kế hoạch thực thi trên dữ liệu thử vẫn quét bảng với hàng đợi mặc định lọc
nhiều trạng thái. Vì vậy lợi ích của index cần được đánh giá theo từng bộ lọc.

## Tìm kiếm và cấu hình runtime

Thử nghiệm FULLTEXT ngram bỏ sót từ khóa một ký tự và các ký tự literal
`%`, `_` và `!` so với hợp đồng tìm chuỗi con. API tiếp tục dùng LIKE.
Giữ các tham số virtual threads và Hikari trong bộ chạy benchmark để đo
riêng trên Kaggle. Bản Studio dùng Batch Fetching, platform threads và
Hikari tối đa 50 kết nối. Cấu hình ứng dụng thông thường giữ các giá trị
runtime hiện có.

## Tối ưu hàng đợi nhân viên

Index `(created_at, id, status, order_type)` cho phép MySQL đọc theo thứ
tự mới nhất khi hàng đợi lọc nhiều trạng thái. Truy vấn vẫn lọc cùng
phạm vi dữ liệu và giữ `ORDER BY created_at DESC, id DESC`. Áp dụng
[V4](../../src/main/resources/db/migration/V4__phase2_employee_queue_index.sql)
cho database hiện có sau các migration chỉ mục trước đó.

Để giữ `totalElements` chính xác, hàng đợi mặc định chuyển tập trạng
thái đang xử lý thành bốn hàng qua `JSON_TABLE` rồi tra cứu từng trạng
thái bằng phép bằng. `STRAIGHT_JOIN` giữ tập nhỏ làm đầu vào của phép
tra cứu. Index `(status, order_type)` hỗ trợ truy vấn có lọc loại đơn.
Cả Batch Fetching và CQRS dùng chung câu đếm. Yêu cầu chỉ định trạng
thái và danh sách của khách tiếp tục dùng truy vấn đếm hiện có.

Đo thử trên hai phân bố dữ liệu cho thấy phép đếm phần bù chậm hơn khi
phần lớn đơn đã hoàn thành. Phương án tra cứu theo từng trạng thái
giảm thời gian đếm ở cả hai phân bố đã thử. Hai index bổ sung cần
được MySQL duy trì khi ghi đơn. [Kết quả SQL và tải 500 VU](../../benchmarks/results/phase2-employee-queue/README.md)

## CQRS bất đồng bộ cho báo cáo bán hàng

Luồng ghi đơn giữ `orders` và `order_items` làm dữ liệu gốc. Worker nhận sự kiện đơn hoàn tất từ RabbitMQ rồi cập nhật `sales_report_daily` trong cùng MySQL. Luồng báo cáo đọc số đơn, số suất và giá trị mỗi ngày từ khóa chính `sale_date`. Báo cáo chấp nhận khoảng trễ của hàng đợi. [API và cách nạp lịch sử](../../README.md#86-cqrs-cho-báo-cáo-bán-hàng-người-2)

Trên Studio 4 CPU logic với MySQL 8.4.13, bộ fixture 50.000 đơn có 8.334 đơn hoàn tất. Trong khoảng từ 26/09 đến 07/10/2026, truy vấn gốc nối `orders` với `order_items`, lọc đơn hoàn tất và tổng hợp theo ngày. Truy vấn CQRS lấy cùng 8 dòng từ `sales_report_daily`. Kết quả từng cột khớp hoàn toàn. Trung vị 7 lượt `EXPLAIN ANALYZE` sau 2 lượt làm nóng là 332 ms cho truy vấn gốc và 0,0257 ms cho truy vấn bảng tổng hợp. Đây là thời gian thực thi SQL cục bộ.

## Tài liệu thiết kế

- [Cache-Aside](https://learn.microsoft.com/en-us/azure/architecture/patterns/cache-aside)
- [CQRS dùng chung kho dữ liệu](https://learn.microsoft.com/en-us/azure/architecture/patterns/cqrs)
- [Chatty I/O và N+1](https://learn.microsoft.com/en-us/azure/architecture/antipatterns/chatty-io/)
