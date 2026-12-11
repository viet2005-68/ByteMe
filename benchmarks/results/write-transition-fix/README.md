# Checkout trước/sau sửa đồng thời trạng thái đơn

Đo nhanh cục bộ bằng `kaggle/k6/checkout.js`, MySQL 8.4 trong Docker, JDK 21,
heap 512 MiB–1 GiB, cache Redis và các worker messaging tắt. Hai JAR từ HEAD
trước sửa và mã sau sửa; nạp lại `schema.sql`, `seed.sql`, `bench-seed.sql`
trước mỗi lượt. Cùng máy, thứ tự trước rồi sau, mỗi bản một lượt:

```
k6 run -e BASE_URL=http://127.0.0.1:18080 -e VU_SCALE=0.1 -e TIME_SCALE=0.1 --summary-export result.json kaggle/k6/checkout.js
```

Tối đa 50 VU, 18 giây tải, token lấy trước khi đo. P95 checkout trước/sau:
440,57 / 618,72 ms; throughput checkout: 35,32 / 33,23 request/s; lỗi HTTP
checkout: 0% / 0%. Kết quả một lượt chịu nhiễu, không đủ kết luận hiệu năng.
Kịch bản không gọi hủy hoặc xác nhận nên không đo trực tiếp chi phí của khóa mới.
File JSON là số liệu thô từ k6; so sánh có ý nghĩa cần nhiều lượt xen kẽ.
