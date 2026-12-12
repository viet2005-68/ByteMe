# Kết quả benchmark (trung vị các lần lặp)

## phase1-mixed

Kịch bản gốc pha 1: foods + search + cart + login (cùng một tài khoản) mỗi vòng lặp

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| fork | 3 | 1 233 | **10 398** | 12 136 | 86.7 | 0.00 | 10177, 10535, 10398 | 377 / 10 | 0 | — | 1 707 | 0.0 | 0 / 0 |
| master | 3 | 147 | **488** | 774 | 973.1 | 0.00 | 468, 488, 499 | 299 / 37 | 0 | 100.0% | 1 916 | 0.0 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | cart | foods | login | search |
|---|---:|---:|---:|---:|
| fork | 3 891 | 3 772 | 11 962 | 3 617 |
| master | 489 | 511 | 480 | 466 |

## mixed-distinct

Như phase1-mixed nhưng login bằng 2.000 tài khoản khác nhau (hash riêng)

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| fork | 3 | 1 231 | **10 464** | 12 259 | 86.8 | 0.00 | 10198, 10524, 10464 | 377 / 10 | 0 | — | 1 750 | 0.0 | 0 / 0 |
| master | 3 | 200 | **1 081** | 1 604 | 525.6 | 10.30 | 1081, 1010, 1185 | 326 / 22 | 0 | 51.8% | 1 961 | 0.0 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | cart | foods | login | search |
|---|---:|---:|---:|---:|
| fork | 3 918 | 3 752 | 12 161 | 3 747 |
| master | 806 | 795 | 1 372 | 723 |

## browse

Chỉ đọc: thực đơn, lọc danh mục, tìm kiếm, chi tiết món, giỏ hàng

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| fork | 3 | 136 | **417** | 681 | 999.2 | 0.00 | 401, 436, 417 | 261 / 92 | 0 | — | 1 786 | 0.0 | 0 / 0 |
| master | 3 | 68 | **230** | 335 | 1 880.9 | 0.00 | 229, 230, 233 | 267 / 44 | 0 | 0.0% | 1 895 | 0.0 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | cart | category | detail | foods | search |
|---|---:|---:|---:|---:|---:|
| fork | 444 | 407 | 390 | 437 | 399 |
| master | 270 | 201 | 197 | 191 | 252 |

## checkout

Ghi: thêm 2 món (1 món hot) vào giỏ rồi đặt đơn, mỗi VU một khách

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| fork | 3 | 473 | **1 434** | 1 850 | 232.4 | 32.26 | 1434, 1429, 1458 | 236 / 109 | 39 834 | — | 1 859 | 3.7 | 8 / 12383 |
| master | 3 | 1 096 | **2 626** | 3 007 | 165.8 | 0.98 | 2626, 2699, 2557 | 145 / 36 | 0 | 0.0% | 1 975 | 55.2 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | add | order |
|---|---:|---:|
| fork | 1 362 | 1 572 |
| master | 2 470 | 2 793 |

## checkout-spread

Ghi: như checkout nhưng 2 món ngẫu nhiên, không có món hot

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| fork | 3 | 443 | **1 361** | 1 763 | 243.7 | 32.54 | 1350, 1361, 1378 | 240 / 107 | 42 282 | — | 1 870 | 2.9 | 8 / 8596 |
| master | 3 | 745 | **1 831** | 2 554 | 236.1 | 0.33 | 2104, 1747, 1831 | 172 / 50 | 0 | 0.0% | 1 933 | 78.7 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | add | order |
|---|---:|---:|
| fork | 1 296 | 1 490 |
| master | 1 730 | 1 978 |

## order-lifecycle

Vòng đời đơn: thêm món #1, đặt đơn, rồi hủy hoặc nhân viên xác nhận -> PROCESSING -> COMPLETED

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| fork | 3 | 485 | **1 450** | 1 886 | 205.2 | 41.26 | 1450, 1466, 1446 | 214 / 79 | 51 696 | — | 1 827 | 16.3 | 1 / 9933 |
| master | 3 | 1 211 | **2 870** | 3 125 | 154.1 | 0.76 | 2925, 2851, 2870 | 146 / 36 | 0 | 0.0% | 1 946 | 38.7 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | add | cancel | complete | confirm | order | processing |
|---|---:|---:|---:|---:|---:|---:|
| fork | 1 338 | 2 331 | 1 307 | 1 323 | 1 504 | 1 313 |
| master | 2 894 | 2 994 | 2 550 | 2 533 | 3 008 | 2 544 |

## order-mixed

Hỗn hợp đồng thời: đặt đơn có món hot (tới 500 VU) + 20 nhân viên xử lý hàng đợi + 50 khách xem lịch sử đơn

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| fork | 3 | 546 | **1 503** | 1 926 | 278.9 | 24.82 | 1503, 1484, 1514 | 246 / 102 | 33 150 | — | 1 886 | 2.5 | 8 / 9488 |
| master | 3 | 1 038 | **2 664** | 3 017 | 220.4 | 1.06 | 2658, 2664, 2724 | 172 / 46 | 0 | 0.2% | 1 948 | 45.7 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | add | confirm | detail | history | order | queue | status |
|---|---:|---:|---:|---:|---:|---:|---:|
| fork | 1 457 | 1 362 | 1 194 | 1 206 | 1 701 | 1 116 | 1 325 |
| master | 2 650 | 1 877 | 2 369 | 2 033 | 2 991 | 1 654 | 1 910 |
