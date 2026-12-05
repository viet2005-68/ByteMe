<!-- Máy local (không phải Kaggle): 11th Gen Intel(R) Core(TM) i7-1185G7 @ 3.00GHz, commit 48c7606 + thay đổi B -->
# RateLimiterBenchmark — 2026-12-03T07:17:22.979632139Z
JVM 23.0.2+7, 8 CPU
Một lượt = ip() + email(), 10.000 user ngẫu nhiên; 3 lần × 2000 ms, lấy trung vị.

## Throughput (lượt login/giây qua rate limiter)

| Luồng | Pha 1 synchronized | Pha 2 ConcurrentHashMap | Tỉ lệ |
| --- | --- | --- | --- |
| 1 | 744,895 | 834,648 | ×1.1 |
| 2 | 505,120 | 1,605,006 | ×3.2 |
| 4 | 513,527 | 1,981,528 | ×3.9 |
| 8 | 514,741 | 3,209,277 | ×6.2 |
| 16 | 544,952 | 3,208,330 | ×5.9 |
| 32 | 527,093 | 3,236,996 | ×6.1 |

## Độ trễ lớn nhất của luồng khác khi một luồng dọn 100.000 bucket (µs)

| Luồng | Pha 1 | Pha 2 |
| --- | --- | --- |
| 4 | 19,881 | 5,971 |
| 16 | 36,981 | 4,118 |
