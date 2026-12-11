# Tái tạo baseline trên máy cục bộ — 12/12/2026

Môi trường: cùng host 12 CPU logic, RAM 7,4 GiB, Java 21, MySQL 8.4.13 và
Redis 7.4 trong container, Node 20 và k6 2.3; JVM heap 512 MiB–2 GiB,
platform threads, Hikari tối đa 50 và tối thiểu 10, rate limit login được nới.
Ứng dụng, database và trình phát tải chia sẻ máy. Không khống chế CPU hay hoạt
động nền, vì vậy đây không phải phép đo trên Kaggle 4 vCPU/30 GiB.

## Phase 1 gốc so với phiên bản hiện tại

Mã Phase 1 là snapshot `ed8be73` từ
`https://github.com/viet2005-68/ByteMe/archive/ed8be73.tar.gz`, schema và seed
`kaggle/dataset` của snapshot (seed giống seed hiện tại). Bản hiện tại build từ
HEAD `b630f309` cộng sửa khóa trạng thái đơn trong working tree. Hai jar được
build trước khi chạy; mỗi phiên bản có database được nạp lại từ schema tương
ứng và cùng seed, cùng cấu hình, mỗi bản một lượt, Phase 1 chạy trước. Các
worker Flash Sale/thông báo/báo cáo tắt. Phase 1 không dùng Redis, bản hiện tại
có Redis cache. Kịch bản `kaggle/k6/phase1-mixed.js`, 180 giây và tối đa 500 VU.

| Chỉ số | Phase 1 | Hiện tại |
|---|---:|---:|
| P95 tổng | 4.579,83 ms | 227,16 ms |
| P99 tổng | 5.895,97 ms | 359,94 ms |
| Request/s theo k6 | 196,04 | 1.772,56 |
| Lỗi HTTP / checks lỗi | 0% / 0% | 0% / 0% |
| Login P95 | 5.747,29 ms | 278,30 ms |
| Foods P95 | 1.413,97 ms | 196,98 ms |
| Search P95 | 1.404,12 ms | 196,21 ms |
| Cart P95 | 1.470,78 ms | 220,33 ms |

Phase 1 không đạt ngưỡng P95/P99 nên k6 exit 99; bản hiện tại exit 0. Kết quả
trên chỉ một lượt và chưa xen kẽ: chưa đủ để kết luận độ ổn định. Kịch bản
đăng nhập liên tục cùng một tài khoản, được lợi đáng kể từ cache xác thực của
bản hiện tại; không áp dụng cho tải nhiều tài khoản hoặc mật khẩu sai. Lượt
Phase 1 ở đây không tái tạo cùng giá trị P95 8,56 giây của Kaggle vì khác máy,
bộ nhớ và cấu hình JVM. Độ lệch không phải bằng chứng commit nguồn không đúng.

SHA-256 jar Phase 1: `e55baebc2f73b7f6b22df477a08106b1c342036b561f5b5f5951591b75d2e42e`.
Jar hiện tại: `33ad3766dc1bd51461af609d68818f1f0fd7f2e0f981828a53f2482c97a93640`.

## Tái tạo baseline đọc cũ

Baseline đọc là commit `4f598bd`, đúng mốc trước tối ưu SQL trong báo cáo
`../phase2-employee-queue/README.md`. Bản hiện tại giống bản trên. Mỗi bản dùng
schema của chính nó; cả hai dùng cùng seed, 50.000 đơn, 1.000 món, kịch bản
`benchmarks/read-perf/run.mjs`, 50 VU, 5 giây làm nóng + 15 giây đo, ba lượt.
Chạy cũ trước rồi hiện tại; cache mặc định của mỗi bản khác nhau (Caffeine
trước, Redis sau). Không đặt thời gian nghỉ giữa các lượt và không ghép cặp,
nên số đo chỉ có giá trị tham khảo cho cả hệ thống, không cô lập riêng SQL.

| Luồng | P95 cũ → hiện tại | RPS thành công cũ → hiện tại | Lỗi |
|---|---:|---:|---:|
| Browse | 86,09 → 72,41 ms | 1.335,10 → 1.263,83 | 0% cả hai |
| Hàng đợi nhân viên | 3.121,37 → 2.118,81 ms | 37,77 → 64,87 | 0% cả hai |

Các số là trung vị ba lượt. SHA-256 jar `4f598bd`:
`eb07fded2505e73928a112261019e757529582eeb8adf532650c296ed90303d3`.

Dữ liệu thô: `phase1/raw/phase1-mixed-1.json`, `phase2/raw/phase1-mixed-1.json`,
`old/read-results.jsonl` và `current/read-results.jsonl`. Các file `.exit` cho
biết k6 có vượt ngưỡng hay không; log text được ghi trong lúc chạy, gitignore
không lưu chúng. Chạy lại bằng `benchmarks/full-suite/run.sh` với `BYTEME_JAR`,
`BYTEME_SCHEMA`, `BYTEME_BENCH_OUT`, `BYTEME_SCENARIOS=phase1-mixed`,
`BYTEME_K6_ONLY=1`, `BYTEME_SKIP_BENCH_SEED=1`, `BYTEME_REPS=1`,
`BYTEME_VU_SCALE=1` và `BYTEME_TIME_SCALE=1`. Chọn output mới mỗi lần chạy.
