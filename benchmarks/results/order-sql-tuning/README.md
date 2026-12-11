# Tối ưu COUNT cho API danh sách đơn — 12/12/2026

Trên cùng máy 12 CPU logic và 7,4 GiB RAM, MySQL 8.4 trong Docker, Redis,
Java 21, platform threads, Hikari tối đa 50 kết nối, Node 20. Seed gồm 50.000
đơn, khoảng 150.000 order item. Cùng database, build trước `33ad3766...` và
build sau `62466c3b...`; MySQL không reset giữa hai bản, bản trước chạy trước.
Các worker messaging tắt. Không khống chế CPU, không đo trên Kaggle. Tất cả
phép đo chỉ gửi `GET /api/orders` của nhân viên, 20 đơn/trang.

## SQL

`plans-before.txt` là EXPLAIN ANALYZE lần lượt cho SELECT trang và COUNT của
bốn nhóm: hàng đợi mặc định; PENDING; hàng đợi DELIVERY; COMPLETED + DINE_IN.
Đó là các SQL tương đương dùng literal, để thấy chi phí từng câu khi không có
tải; các giá trị không phải phân vị. COUNT lần lượt khoảng 20,6; 4,1; 16,0;
6,8 ms, trang khoảng 0,3–0,8 ms. Chúng không thay thế kế hoạch prepared thực tế.

`prepared-plans.txt` chạy cả hai phiên bản COUNT qua PREPARE/EXECUTE. Với
PENDING, trước dùng index lookup phải đọc bảng, 16,3 ms; sau dùng covering
index, 4,95 ms. COMPLETED + DINE_IN: trước 25,0 ms, sau 11,8 ms, cũng chuyển
sang covering index. Đây là mỗi câu một lượt, không phải thời gian API.
Truy vấn cũ có điều kiện `(? IS NULL OR user_id=?)`, còn truy vấn mới cho nhân
viên chỉ lọc status và loại đơn; tổng vẫn chính xác. Các bộ lọc mặc định và
DELIVERY không đổi truy vấn COUNT. Hai file `.sql` chứa lệnh tái tạo.

## HTTP, workload hỗn hợp

Ba lượt cho mỗi mức, mỗi lượt làm nóng 5 giây, đo 15 giây, nghỉ 5 giây; bốn
bộ lọc được trộn bởi `benchmarks/read-perf/run.mjs`. Dữ liệu trong `before.jsonl`
và `after.jsonl`. Giá trị là trung vị ba lượt.

| VU | P95 trước → sau | RPS thành công trước → sau | Lỗi trước → sau |
|---|---:|---:|---:|
| 50 | 2.008 → 2.004 ms | 67,71 → 86,99 | 0% → 0% |
| 100 | 2.035 → 2.294 ms | 91,57 → 101,45 | 0% → 0% |

P95 hỗn hợp ở 100 VU tăng trong phép đo này; không thể khẳng định cải thiện
độ trễ toàn API. Phép đo không xen kẽ, hiệu ứng warm-up/bộ nhớ đệm và tải máy
có thể ảnh hưởng. Snapshot Hikari trước ở 50 VU có 46/50 kết nối đang dùng,
max thời gian chờ kết nối 782 ms; snapshot sau ở 100 VU có 50/50 đang dùng,
49 đang chờ, max 1.987 ms, không có timeout. Hai snapshot ở tải khác nhau và
không thể dùng để so sánh trước/sau; chỉ cho thấy chờ pool là phần cần đo tiếp.

## HTTP, tách từng bộ lọc

Một lượt duy nhất mỗi bộ lọc ở 50 VU, làm nóng 3 giây rồi đo 10 giây; bản
trước chạy đủ bốn bộ lọc rồi mới đến bản sau. Đây là kiểm tra nhanh, không phải
trung vị hay bằng chứng bền vững, số thô tại `filters-before.jsonl` và
`filters-after.jsonl`.

| Bộ lọc | P95 trước → sau (ms) | RPS trước → sau | Lỗi |
|---|---:|---:|---:|
| Hàng đợi mặc định | 2.427 → 2.295 | 30,68 → 30,59 | 0% cả hai |
| PENDING | 730 → 258 | 105,98 → 290,87 | 0% cả hai |
| Hàng đợi DELIVERY | 595 → 533 | 142,15 → 146,50 | 0% cả hai |
| COMPLETED + DINE_IN | 821 → 325 | 107,52 → 242,86 | 0% cả hai |

Chỉ hai bộ lọc có trạng thái cụ thể đổi truy vấn COUNT, nên không quy kết mức
biến động ở hai bộ lọc còn lại cho thay đổi này. Nên chạy thêm các lượt ghép
cặp, phân phối trạng thái thực tế và đo thời gian SQL/pool theo từng bộ lọc.
Không thêm bảng, trigger hoặc thay đổi các luồng ghi.
