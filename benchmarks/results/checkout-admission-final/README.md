# Xác nhận bản build cuối

Chạy một lượt bổ sung sau khi chuyển exception admission sang package `common`;
cùng cấu hình và kịch bản với [phép đo trước/sau](../checkout-admission-comparison/README.md).

500 checkout: 50 HTTP 201, 450 HTTP 409 INSUFFICIENT_STOCK, 0 HTTP 503,
0 xung đột khóa hoặc lỗi khác. P95 các request 201: 1.564 ms; P95 409: 3.219
ms; P95 GET tìm kiếm ở 3 VU trong 5 giây: 33 ms, 0 lỗi đọc. Hikari ghi 0
timeout. DB có 50 đơn, tồn kho 0, 450 khách còn món trong giỏ, không có đơn
trùng hoặc khách vừa có đơn vừa còn giỏ. Cả invariant tồn kho và ngưỡng k6
đều đạt. Đây là một lượt xác nhận, không đảm bảo các lượt khác sẽ không 503.
