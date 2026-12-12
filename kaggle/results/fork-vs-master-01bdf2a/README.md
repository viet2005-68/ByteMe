# Bản lúc fork (510f641) so với master (01bdf2a), Kaggle CPU

Chạy ngày 12/12/2026 bằng `kaggle/script/byteme_fork_vs_master_benchmark.ipynb` (notebook Kaggle `beckbendavid/byteme-fork-vs-master-v2`, dataset `beckbendavid/byteme-order-api-bench`).

- Máy: Kaggle CPU 4 vCPU Intel Xeon 2,20 GHz, 31 GB RAM; MySQL 8.0, Redis 7.0, RabbitMQ 3.12, OpenJDK 21, k6 1.4.2, chạy chung máy.
- `master` 01bdf2a đã gộp: ADR-02 (Redis Cache-Aside, CQRS, Flash Sale qua RabbitMQ, Outbox), ADR-03 (nhất quán luồng ghi), ADR-04 (bulkhead, timeout, bảo mật), ADR-01/05/06 (bộ đo, truy cập dữ liệu, cache xác thực), bản sửa race trạng thái đơn.
- 500 VU (30 s lên 50, 1 phút lên 200, 1 phút lên 500, 30 s về 0). Trung vị 3 lượt.
- Sau mỗi lượt kiểm tra bất biến: với mọi món, `tồn kho + tổng số lượng trong các đơn chưa hủy` không đổi; không có đơn rỗng.

| Kịch bản | Chỉ số | fork | master |
| --- | --- | ---: | ---: |
| Kịch bản pha 1 (`phase1-mixed`) | P95 / P99 | 10.398 / 12.136 ms | **488 / 774 ms** ✅ |
| | RPS / lỗi | 87 / 0% | **973 / 0%** |
| 2.000 tài khoản (`mixed-distinct`) | P95 / RPS | 10.464 ms / 87 | 1.081 ms / 526 |
| | Lỗi | 0% | 10,3% (bulkhead đăng nhập trả 503, ADR-04) |
| Chỉ đọc (`browse`) | P95 / RPS | 417 ms / 999 | **230 ms / 1.881** |
| | CPU MySQL | 92% | 44% |
| Đặt đơn, món hot (`checkout`) | Đơn tạo/giây | 3,7 | **55,2** |
| | Lỗi / deadlock mỗi lượt | 32,3% / 39.834 | 0,98% / 0 |
| | Tồn kho lệch | **8 món, 12.383 đơn vị** | 0 |
| Đặt đơn, không món hot (`checkout-spread`) | Đơn tạo/giây | 2,9 | **78,7** |
| | Lỗi / tồn kho lệch | 32,5% / 8 món, 8.596 đơn vị | 0,33% / 0 |
| Vòng đời đơn (`order-lifecycle`) | Đơn tạo/giây | 16,3 | 38,7 |
| | Lỗi / tồn kho lệch | 41,3% / 1 món, 9.933 đơn vị | 0,76% / 0 |
| Hỗn hợp (`order-mixed`) | Đơn tạo/giây | 2,5 | 45,7 |
| | Lỗi / tồn kho lệch | 24,8% / 8 món, 9.488 đơn vị | 1,06% / 0 |
| Chung | RAM java tối đa | ~1,8 GB | ~1,9 GB |

P95 của bản fork ở các kịch bản ghi thấp hơn `master` vì phần lớn request của nó **thất bại nhanh** (deadlock). Số đáng so là số đơn tạo được mỗi giây, tỷ lệ lỗi và tồn kho lệch.
Chi tiết từng lượt, từng endpoint: `summary.md`, `results.jsonl`; log thô: `raw.tar.gz`.
