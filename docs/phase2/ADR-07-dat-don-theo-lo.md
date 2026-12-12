# ADR-07: Đặt đơn theo lô (micro-batching)

Nhánh: `phase2/order-batching`. Code: `service/CheckoutCoordinator.java`, `OrderService.createBatch`.
Kết quả Kaggle: `kaggle/results/phase2-order-batching/`.

## Vấn đề (đo trên `master` 01bdf2a)

- **Đặt đơn tuần tự trên hàng món.** Mỗi lần đặt đơn giữ khóa X trên hàng `foods` của từng món tới lúc COMMIT (ADR-03, ADR-05). Thực đơn có 8 món đang bán, nên với 500 khách thì hầu như mọi đơn đều tranh nhau vài hàng. Thông lượng bị chặn ở mức khoảng 50 đơn/giây, trong khi CPU còn dư (java khoảng 140/400%): đây là **giới hạn do khóa**, không phải do CPU. Mỗi đơn trả trọn một lần COMMIT (fsync) trong lúc đang giữ khóa.
- **Đợt đặt đơn làm cạn pool kết nối.** Mỗi request đang chờ khóa vẫn giữ một kết nối DB. 50 kết nối bị chiếm hết, nên các thao tác **không tranh món** (nhân viên xác nhận đơn, khách xem lịch sử) cũng phải chờ quá 3 s rồi nhận `503` (ADR-04). Lỗi kịch bản hỗn hợp: khoảng 8% trên máy local.

## Quyết định

Gộp các yêu cầu đặt đơn đang chờ thành lô, đặt cả lô trong **một** transaction (tactic hiệu năng "quản lý yêu cầu: hàng đợi", cùng họ với group commit và queue-based load leveling).

1. `OrderController` gọi `CheckoutCoordinator.submit`. Request được kiểm tra hợp lệ ngay (lỗi đầu vào trả `400` như cũ), rồi vào một hàng đợi có giới hạn (2.000 chỗ).
2. Một số ít luồng xử lý (mặc định 4) lấy request đầu tiên, rồi **gom thêm mọi request đang có sẵn** (tối đa 32, mỗi khách một đơn). Lô tự lớn theo tải: ít request thì lô chỉ có 1 đơn và đi đúng đường `OrderService.create` cũ, không chờ thêm.
3. `OrderService.createBatch` chạy trong một transaction:
   1. Khóa giỏ của từng khách theo mã khách tăng dần.
   2. Chèn header đơn và dọn giỏ của từng khách.
   3. Trừ kho **một lần mỗi món cho tổng số lượng của cả lô** (cùng đường `reserveStock` của ADR-05, theo mã món tăng dần).
   4. Đọc ảnh chụp tên/giá, thêm dòng đơn, COMMIT một lần.
4. Lô gặp bất kỳ lỗi nào (giỏ rỗng, thiếu kho, món ngừng bán, lỗi DB) thì **rollback toàn bộ**, rồi từng đơn được đặt lại riêng bằng `create`. Mỗi khách nhận đúng kết quả như khi không gộp.
5. Request chỉ bị từ chối (`503 CHECKOUT_BUSY`, `Retry-After: 1`) khi hàng đợi đầy hoặc chờ **trong hàng** quá 5 s. Request đã được lấy vào lô thì luôn chờ tới khi có kết quả, nên không có trường hợp client nhận `503` mà đơn vẫn được tạo.

Kết quả của thiết kế này:
- Khóa hàng món và lần COMMIT được chia cho tối đa 32 đơn.
- Đặt đơn chỉ chiếm tối đa 4 kết nối DB (số luồng xử lý); phần còn lại của pool dành cho các thao tác khác.

Cấu hình: `ORDER_BATCHING_ENABLED`, `ORDER_BATCHING_WORKERS`, `ORDER_BATCHING_MAX_BATCH`, `ORDER_BATCHING_MAX_QUEUE`, `ORDER_BATCHING_MAX_QUEUE_WAIT`.
Metrics: `byteme_orders_batching_{queued,batches,orders,fallbacks,rejected}`.

## Kết quả (Kaggle CPU, cùng phiên, trung vị 3 lượt)

| Kịch bản | master | đặt theo lô (4 luồng) |
| --- | ---: | ---: |
| `checkout` (món hot): đơn/giây, P95, lỗi | 47,4 · 3.004 ms · 1,66% | **134,7 · 1.096 ms · 0%** |
| `checkout-spread`: đơn/giây, P95, lỗi | 70,0 · 2.049 ms · 0,64% | **131,1 · 1.393 ms · 0%** |
| `order-lifecycle`: đơn/giây, P95, lỗi | 34,0 · 3.193 ms · 1,17% | **62,7 · 1.916 ms · 0,01%** |
| `order-mixed`: đơn/giây, P95, lỗi | 38,6 · 3.012 ms · 1,95% | **86,7 · 1.427 ms · 0,01%** |
| `order-mixed`: P95 nhân viên xác nhận / khách xem lịch sử | 2.179 / 2.398 ms | **766 / 788 ms** |
| Hikari timeout mỗi lượt | 167–845 | 0–9 |
| `browse` P95 | 269 ms | 262 ms (không ảnh hưởng) |
| Tồn kho lệch, deadlock | 0, 0 | 0, 0 |

Với 1 luồng xử lý, thông lượng gần bằng 4 luồng, nhưng P95 đặt đơn cao (2,7–5,3 s) vì mọi đơn chờ một luồng. Vì vậy mặc định là 4 luồng.
Chi tiết: `kaggle/results/phase2-order-batching/README.md`.

## Kiểm chứng

- `CheckoutCoordinatorTest`:
  - các đơn chờ của nhiều khách được gộp một lô;
  - lô lỗi thì đặt lại từng đơn, mỗi khách nhận đúng lỗi của mình;
  - hai đơn của cùng khách không vào cùng lô;
  - hàng đầy hoặc chờ quá hạn trả `503`, và đơn đã bỏ cuộc không bao giờ được đặt sau đó;
  - đầu vào sai bị từ chối trước khi xếp hàng.
- `CheckoutBatchingIntegrationTest` (MySQL thật, qua đúng đường của API):
  - 60 khách mua món còn 50 suất: đúng 50 đơn thành công, 10 đơn `INSUFFICIENT_STOCK`, tồn kho về 0;
  - 80 khách đặt cùng lúc: mỗi đơn chứa đúng giỏ của khách đó, tồn kho giảm đúng tổng đã bán.
- Bộ đo Kaggle (ADR-01) kiểm tra bất biến sau mỗi lượt: với mọi món, `tồn kho + tổng số lượng trong các đơn chưa hủy` không đổi; không có đơn rỗng.

## Đánh đổi

- Thêm độ phức tạp: hàng đợi trong bộ nhớ, luồng nền, đường đặt lại từng đơn.
- Một đơn lỗi làm cả lô phải chạy lại từng đơn. Khi kho sắp hết hoặc nhiều khách gửi giỏ rỗng, thông lượng tụt về mức của đặt từng đơn.
- Hàng đợi nằm trong bộ nhớ của một instance. Nếu tiến trình chết, các request đang chờ mất theo, nhưng client của chúng cũng mất kết nối, nên không có đơn nào được báo thành công mà không được lưu. Khi chạy nhiều instance (ADR-04), mỗi instance gộp lô riêng.
- Số luồng xử lý là giới hạn trên số kết nối mà đặt đơn chiếm. Quá ít luồng làm mất song song cho các đơn không tranh món.
