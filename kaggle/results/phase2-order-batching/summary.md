# Kết quả benchmark (trung vị các lần lặp)

## browse

Chỉ đọc: thực đơn, lọc danh mục, tìm kiếm, chi tiết món, giỏ hàng

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| master | 3 | 89 | **269** | 392 | 1 582.0 | 0.00 | 269, 255, 269 | 273 / 42 | 0 | 0.0% | 1 898 | 0.0 | 0 / 0 |
| batch-w4 | 3 | 87 | **262** | 382 | 1 601.4 | 0.00 | 254, 266, 262 | 272 / 42 | 0 | 0.0% | 1 902 | 0.0 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | cart | category | detail | foods | search |
|---|---:|---:|---:|---:|---:|
| master | 320 | 228 | 239 | 216 | 282 |
| batch-w4 | 299 | 231 | 228 | 217 | 279 |

## checkout

Ghi: thêm 2 món (1 món hot) vào giỏ rồi đặt đơn, mỗi VU một khách

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| master | 3 | 1 350 | **3 004** | 3 345 | 142.8 | 1.66 | 3381, 3004, 3004 | 152 / 37 | 0 | 0.0% | 1 968 | 47.4 | 0 / 0 |
| batch-w1 | 3 | 102 | **2 227** | 2 806 | 397.3 | 0.00 | 2288, 2224, 2227 | 206 / 58 | 0 | 0.0% | 1 910 | 132.4 | 0 / 0 |
| batch-w4 | 3 | 419 | **1 096** | 1 560 | 404.2 | 0.00 | 1096, 1078, 1099 | 210 / 61 | 0 | 0.0% | 1 925 | 134.7 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | add | order |
|---|---:|---:|
| master | 2 849 | 3 136 |
| batch-w1 | 162 | 2 738 |
| batch-w4 | 930 | 1 273 |

## checkout-spread

Ghi: như checkout nhưng 2 món ngẫu nhiên, không có món hot

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| master | 3 | 852 | **2 049** | 2 706 | 209.8 | 0.64 | 1986, 2049, 2094 | 182 / 51 | 0 | 0.0% | 1 935 | 70.0 | 0 / 0 |
| batch-w1 | 3 | 98 | **2 323** | 2 760 | 390.9 | 0.00 | 2301, 2323, 2441 | 205 / 57 | 0 | 0.0% | 1 928 | 130.3 | 0 / 0 |
| batch-w4 | 3 | 399 | **1 393** | 1 775 | 393.4 | 0.00 | 1428, 1393, 1220 | 211 / 62 | 0 | 0.0% | 1 937 | 131.1 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | add | order |
|---|---:|---:|
| master | 1 914 | 2 219 |
| batch-w1 | 157 | 2 675 |
| batch-w4 | 719 | 1 639 |

## order-lifecycle

Vòng đời đơn: thêm món #1, đặt đơn, rồi hủy hoặc nhân viên xác nhận -> PROCESSING -> COMPLETED

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| master | 3 | 1 393 | **3 193** | 3 458 | 135.0 | 1.17 | 3163, 3216, 3193 | 150 / 37 | 0 | 0.0% | 1 976 | 34.0 | 0 / 0 |
| batch-w1 | 3 | 151 | **4 977** | 5 352 | 235.6 | 0.96 | 5005, 4936, 4977 | 175 / 48 | 0 | 0.0% | 1 963 | 58.2 | 0 / 0 |
| batch-w4 | 3 | 727 | **1 916** | 2 570 | 251.0 | 0.01 | 1899, 1916, 1937 | 180 / 49 | 0 | 0.0% | 1 989 | 62.7 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | add | cancel | complete | confirm | order | processing |
|---|---:|---:|---:|---:|---:|---:|
| master | 3 187 | 3 320 | 2 822 | 2 829 | 3 365 | 2 852 |
| batch-w1 | 356 | 497 | 77 | 138 | 5 327 | 92 |
| batch-w4 | 1 696 | 1 880 | 1 318 | 1 380 | 2 427 | 1 356 |

## order-mixed

Hỗn hợp đồng thời: đặt đơn có món hot (tới 500 VU) + 20 nhân viên xử lý hàng đợi + 50 khách xem lịch sử đơn

| Biến thể | Lượt | P50 (ms) | P95 (ms) | P99 (ms) | RPS thành công | Lỗi (%) | P95 từng lượt | CPU java/mysqld (%) | Deadlock | Cache hit | RAM java max (MB) | Đơn tạo/s | Bất biến hỏng (món / đơn vị) |
|---|---:|---:|---:|---:|---:|---:|---|---|---:|---:|---:|---:|---|
| master | 3 | 1 212 | **3 012** | 3 387 | 187.3 | 1.95 | 3199, 3004, 3012 | 180 / 45 | 0 | 0.2% | 1 967 | 38.6 | 0 / 0 |
| batch-w1 | 3 | 118 | **4 016** | 5 152 | 392.3 | 0.39 | 3834, 4016, 4067 | 228 / 85 | 0 | 0.2% | 1 944 | 56.5 | 0 / 0 |
| batch-w4 | 3 | 537 | **1 427** | 1 961 | 386.3 | 0.01 | 1484, 1427, 1420 | 233 / 78 | 0 | 0.2% | 1 944 | 86.7 | 0 / 0 |

P95 theo endpoint (ms):

| Biến thể | add | confirm | detail | history | order | queue | status |
|---|---:|---:|---:|---:|---:|---:|---:|
| master | 3 009 | 2 179 | 2 624 | 2 398 | 3 335 | 1 981 | 2 343 |
| batch-w1 | 384 | 241 | 119 | 224 | 5 267 | 275 | 215 |
| batch-w4 | 1 173 | 766 | 779 | 788 | 1 870 | 798 | 753 |
