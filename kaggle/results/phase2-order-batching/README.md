# API đặt đơn: master (01bdf2a) so với đặt đơn theo lô (ADR-07), Kaggle CPU

Chạy ngày 12/12/2026 bằng `kaggle/script/byteme_order_api_benchmark.ipynb` (notebook Kaggle `beckbendavid/byteme-order-batching`, dataset `beckbendavid/byteme-order-api-bench`).
Máy, tải và cách đo giống `kaggle/results/fork-vs-master-01bdf2a/`. Trung vị 3 lượt.

| Biến thể | Nội dung |
| --- | --- |
| `master` | 01bdf2a |
| `batch-w1` | + đặt đơn theo lô, 1 luồng xử lý |
| `batch-w4` | + đặt đơn theo lô, 4 luồng xử lý (mặc định) |

| Kịch bản | Chỉ số | master | batch-w1 | batch-w4 |
| --- | --- | ---: | ---: | ---: |
| `checkout` (món hot) | Đơn tạo/giây | 47,4 | 132,4 | **134,7** (×2,8) |
| | P95 tổng / P95 đặt đơn | 3.004 / 3.136 ms | 2.227 / 2.738 ms | **1.096 / 1.273 ms** |
| | Lỗi / Hikari timeout | 1,66% / 423 | 0% / 0 | **0% / 1** |
| `checkout-spread` | Đơn tạo/giây | 70,0 | 130,3 | **131,1** (+87%) |
| | P95 tổng / lỗi | 2.049 ms / 0,64% | 2.323 ms / 0% | **1.393 ms / 0%** |
| `order-lifecycle` | Đơn tạo/giây | 34,0 | 58,2 | **62,7** (+84%) |
| | P95 tổng / lỗi | 3.193 ms / 1,17% | 4.977 ms / 0,96% | **1.916 ms / 0,01%** |
| `order-mixed` | Đơn tạo/giây | 38,6 | 56,5 | **86,7** (×2,2) |
| | P95 tổng / lỗi | 3.012 ms / 1,95% | 4.016 ms / 0,39% | **1.427 ms / 0,01%** |
| | P95 nhân viên: hàng đợi / xác nhận / chuyển trạng thái | 1.981 / 2.179 / 2.343 ms | 275 / 241 / 215 ms | 798 / 766 / 753 ms |
| | P95 khách: lịch sử / chi tiết đơn | 2.398 / 2.624 ms | 224 / 119 ms | 788 / 779 ms |
| `browse` (không đặt đơn) | P95 / RPS | 269 ms / 1.582 | — | 262 ms / 1.601 |
| Mọi kịch bản | Tồn kho lệch / deadlock | 0 / 0 | 0 / 0 | 0 / 0 |

## Đọc kết quả

- Gộp lô gỡ được giới hạn "mỗi đơn một lần khóa + một lần COMMIT": số đơn mỗi giây tăng 1,8–2,8 lần, lỗi về gần 0.
- Hikari timeout (request chờ kết nối DB quá 3 s) từ 167–845 mỗi lượt về 0–9, vì đặt đơn chỉ chiếm tối đa 4 kết nối. Thao tác của nhân viên và khách xem đơn nhanh hơn khoảng 3 lần.
- `batch-w1` (1 luồng) cho thông lượng đặt đơn gần bằng `batch-w4` và nhường pool tối đa cho thao tác khác (P95 của chúng chỉ 100–300 ms). Nhưng mọi đơn phải chờ một luồng duy nhất, nên P95 của đặt đơn cao (2,7–5,3 s). 4 luồng cân bằng hơn và là mặc định.
- Luồng đọc không bị ảnh hưởng.
- Chưa đạt P95 < 500 ms cho đặt đơn ở 500 VU vòng kín. Phần còn lại là thời gian xếp hàng chờ lô và chi phí CPU của các request thêm giỏ.
