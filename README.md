# ByteMe — Hệ thống Đặt đồ ăn (Restaurant Ordering Backend)

Backend REST API đặt món cho nhà hàng phục vụ một cơ sở duy nhất, hỗ trợ ăn tại chỗ (`DINE_IN`) và giao hàng tận nơi (`DELIVERY`).

- **Ngôn ngữ & Nền tảng:** Java 21, Spring Boot 3.5.16, MySQL 8.4, Spring Data JPA, Spring Security (JWT RS256).
- **Tài liệu API:**
  - Swagger UI: http://localhost:8080/swagger-ui/index.html
  - Đặc tả OpenAPI 3.0: http://localhost:8080/openapi.yaml
- **Tài liệu thiết kế chi tiết:** Xem thư mục [docs/](docs/).

---

## 1. Tính năng chính

- **Xác thực & Phân quyền (RBAC):** Đăng ký tài khoản, đăng nhập cấp token JWT bất đối xứng (RS256) kèm refresh token, giới hạn tần suất hai lớp (gateway Nginx và backend, bộ đếm trong bộ nhớ hoặc Redis) chống dò mật khẩu. Ba vai trò độc lập:
  - `CUSTOMER`: Duyệt thực đơn, quản lý giỏ hàng, đặt đơn, xem và hủy đơn của mình (khi ở `PENDING`).
  - `EMPLOYEE`: Tra cứu danh sách đơn cần xử lý, xác nhận đơn và cập nhật tiến độ (`CONFIRMED`, `PROCESSING`, `SHIPPING`, `COMPLETED`, `CANCELLED`).
  - `ADMIN`: Quản trị thực đơn (thêm, cập nhật giá/tồn kho, ngừng kinh doanh món ăn).
- **Thực đơn & Giỏ hàng:** Xem danh sách món ăn, lọc theo danh mục, tìm kiếm theo từ khóa; giỏ hàng lưu theo từng tài khoản khách hàng.
- **Tạo đơn hàng (Checkout):** Trừ tồn kho và làm rỗng giỏ hàng đồng bộ trong **một database transaction duy nhất**. Lưu snapshot cố định tên và đơn giá món ăn tại thời điểm mua.
- **Vòng đời đơn hàng:** Tự động hoàn lại tồn kho khi đơn chuyển sang `CANCELLED` (áp dụng cả khi khách hủy hoặc nhân viên hủy).

---

## 2. Kiến trúc & Cấu trúc mã nguồn

Mã nguồn được tổ chức theo **kiến trúc phân tầng kỹ thuật (Package-by-Layer)** với ranh giới trách nhiệm rõ ràng (API → Nghiệp vụ → Truy cập dữ liệu):

- [**`controller`**](file:///src/main/java/org/example/controller): Tiếp nhận HTTP/JSON, kiểm tra ràng buộc đầu vào (`@Valid`), bóc tách `CurrentUser`.
- [**`service`**](file:///src/main/java/org/example/service): Xử lý quy tắc nghiệp vụ, quản lý giao dịch (`@Transactional`). Tầng nghiệp vụ **độc lập hoàn toàn với web framework và thư viện DB** (được kiểm tra tự động bởi ArchUnit).
- [**`repository`**](file:///src/main/java/org/example/repository): Truy cập dữ liệu thông qua Spring Data JPA.
- [**`entity`**](file:///src/main/java/org/example/entity): Các JPA entity (`User`, `Food`, `Cart`, `Order`...) và enums nghiệp vụ (`OrderStatus`, `OrderType`, `PaymentMethod`).
- [**`dto`**](file:///src/main/java/org/example/dto): Request / Response DTOs.
- [**`config`** & **`platform`**](file:///src/main/java/org/example/platform): Cấu hình Spring Security, JWT RS256, BCrypt qua bulkhead, các filter giới hạn tần suất cho đăng nhập và API.
- [**`common`** & **`shared`**](file:///src/main/java/org/example/common): Xử lý ngoại lệ tập trung (`GlobalErrors`, `BusinessException`), tiện ích xác thực người dùng.

```text
src/main/java/org/example/
├── controller/       # AuthController, FoodController, CartController, OrderController
├── service/          # RegisterService, LoginService, FoodService, CartService, OrderService
├── repository/       # AccountRepository, FoodRepository, CartRepository, OrderRepository
├── entity/           # User, Food, Category, Cart, CartItem, Order, OrderItem, enums
├── dto/              # Request / Response DTOs
├── config/           # SecurityConfiguration
├── platform/         # BCryptPasswordHasher, LocalRsaTokenIssuer, LoginIpFilter...
├── common/           # BusinessException, GlobalErrors, CurrentUser, ApiError
└── shared/api/       # AuthenticatedUser, Role
```

### Các vấn đề chính của phase 1

| Nhóm | Vấn đề ở phase 1 | Hướng cải tiến ở phase 2 |
|---|---|---|
| Tính đúng đắn khi ghi đồng thời | Có thể bán quá kho, hoàn kho hai lần, mất món trong giỏ hoặc ghi đè tồn kho khi admin sửa món. | Khóa giỏ và đơn; cập nhật kho có điều kiện; thêm version cho món. |
| Khả năng chịu tải của checkout | Nhiều đơn cùng tranh khóa món hot, dễ deadlock và giữ connection trong lúc chờ. | Thống nhất thứ tự khóa; giới hạn tải bằng queue và worker; gom đơn theo batch. |
| Hiệu năng luồng đọc | Đọc menu lặp lại qua DB; một số đường đọc giỏ và đơn có nhiều lượt truy vấn; hàng đợi nhân viên cần tối ưu theo bộ lọc. | Cache thực đơn, lấy dữ liệu theo nhóm, cải thiện truy vấn và index. |
| Đăng nhập và tài nguyên CPU | Nhiều phép BCrypt cùng chạy tranh CPU; rate limiter cũ có điểm khóa chung. | Bulkhead cho BCrypt, tối ưu bộ đếm rate limit, thêm cache xác minh và refresh token. |
| Bảo vệ và quan sát khi quá tải | Baseline chủ yếu đo từ k6 nên chưa xác định rõ nút thắt; một số timeout và giới hạn tài nguyên chưa phù hợp. | Bổ sung giới hạn, timeout và metric; đối soát DB sau tải và tăng cường bảo mật. |

Trong [baseline phase 1](kaggle/results/phase1-baseline/README.md), kịch bản đọc và đăng nhập đạt 0% request lỗi nhưng P95 là 8,56 giây, vượt mục tiêu 500 ms. Lần đo này chưa đủ dữ liệu phía server để xác định riêng nguyên nhân. Các vấn đề nhất quán được mô tả trong [ADR-03](docs/phase2/ADR-03-nhat-quan-luu-ghi.md).

---

## 3. Cài đặt và khởi chạy

### Yêu cầu môi trường
- Java 21 trở lên
- Docker & Docker Compose
- Python 3 (thư viện `cryptography==50.0.2` để sinh cặp khóa RSA cho JWT)

### Bước 1: Chuẩn bị cặp khóa RSA cho JWT
```sh
python3 -m venv .venv

# Linux / macOS:
.venv/bin/pip install cryptography==50.0.2
.venv/bin/python scripts/generate-keys.py

# Windows (PowerShell):
.\.venv\Scripts\pip install cryptography==50.0.2
.\.venv\Scripts\python scripts/generate-keys.py
```

### Bước 2: Khởi chạy hệ thống

#### Cách 1: Sử dụng Docker Compose (Khuyên dùng)
```sh
# Chuẩn bị bản sao khóa phân quyền cho container Docker
python scripts/prepare-docker-keys.py

# Khởi chạy MySQL và Backend
docker compose up --build -d

# Nạp dữ liệu mẫu vào MySQL (chạy một lần)
docker compose exec mysql sh -c 'mysql -u"$MYSQL_USER" -p"$MYSQL_PASSWORD" "$MYSQL_DATABASE" < /opt/byteme/seed.sql'
```

#### Cách 2: Chạy trực tiếp trên máy host (Local JVM)
1. Chạy riêng container MySQL:
   ```sh
   docker compose up mysql -d
   ```
2. Khởi chạy backend qua Maven Wrapper:
   - **Linux / macOS**:
     ```sh
     DB_URL=jdbc:mysql://localhost:3306/starter DB_USERNAME=starter DB_PASSWORD=local-development-only ./mvnw spring-boot:run
     ```
   - **Windows (PowerShell)**:
     ```powershell
     $env:DB_URL="jdbc:mysql://localhost:3306/starter"; $env:DB_USERNAME="starter"; $env:DB_PASSWORD="local-development-only"; .\mvnw.cmd spring-boot:run
     ```

### Bước 3: Tài khoản thử nghiệm (Seed Accounts)
Sau khi nạp `seed.sql`, hệ thống có sẵn các tài khoản với mật khẩu chung là **`ByteMeDemo!2026`**:
- **ADMIN:** `admin@byteme.example` (thêm, sửa, ngừng kinh doanh món)
- **EMPLOYEE:** `huong.employee@byteme.example` hoặc `nam.employee@byteme.example` (tiếp nhận & xử lý đơn)
- **CUSTOMER:** `an.customer@byteme.example`, `binh.customer@byteme.example` (đặt món, quản lý giỏ hàng)

Sinh nhanh token JWT fixture để kiểm tra phân quyền:
```sh
bash scripts/issue-local-tokens.sh
```

---

## 4. Danh sách API (18 Use Cases)

| UC | Method | Endpoint | Quyền hạn | Mô tả tóm tắt |
| :--- | :--- | :--- | :--- | :--- |
| **UC01** | POST | `/api/auth/register` | Public | Đăng ký tài khoản khách hàng |
| **UC02** | POST | `/api/auth/token` | Public | Đăng nhập và nhận accessToken JWT |
| **UC03** | GET | `/api/foods?categoryId=` | Public | Xem danh sách món ăn đang bán |
| **UC04** | GET | `/api/foods/{id}` | Public | Xem chi tiết thông tin một món ăn |
| **UC05** | GET | `/api/foods/search?q=&categoryId=` | Public | Tìm kiếm món ăn theo từ khóa và danh mục |
| **UC06** | POST | `/api/foods` | ADMIN | Thêm món ăn mới vào thực đơn |
| **UC07** | PUT | `/api/foods/{id}` | ADMIN | Cập nhật thông tin món ăn, giá bán, tồn kho |
| **UC08** | DELETE | `/api/foods/{id}` | ADMIN | Ngừng kinh doanh món ăn (Soft delete) |
| **UC09** | GET | `/api/cart` | CUSTOMER | Xem giỏ hàng hiện tại của khách |
| **UC10** | POST | `/api/cart/items` | CUSTOMER | Thêm món ăn vào giỏ hàng |
| **UC11** | PUT | `/api/cart/items/{cartItemId}` | CUSTOMER | Cập nhật số lượng món trong giỏ |
| **UC12** | DELETE | `/api/cart/items/{cartItemId}` | CUSTOMER | Xóa món khỏi giỏ hàng |
| **UC13** | POST | `/api/orders` | CUSTOMER | Tạo đơn hàng mới từ giỏ hàng hiện tại |
| **UC14** | GET | `/api/orders/{orderId}` | CUSTOMER / EMPLOYEE | Xem chi tiết đơn hàng (khách chỉ xem đơn của mình) |
| **UC15** | DELETE | `/api/orders/{orderId}` | CUSTOMER | Khách hủy đơn hàng của mình (khi ở PENDING) |
| **UC16** | POST | `/api/orders/{orderId}/confirm` | EMPLOYEE | Tiếp nhận và xác nhận đơn hàng |
| **UC17** | PUT | `/api/orders/{orderId}/status` | EMPLOYEE | Cập nhật trạng thái đơn (chế biến, giao hàng, hoàn thành, hủy) |
| **UC18** | GET | `/api/orders?status=&orderType=&page=&size=` | EMPLOYEE | Tra cứu danh sách đơn hàng cần xử lý có phân trang |

---

## 5. Quy trình Đặt hàng & Vòng đời đơn

### Tạo đơn hàng (`POST /api/orders`)
Client không gửi danh sách món hay đơn giá; hệ thống tự đọc từ giỏ hàng hiện tại và tính toán tổng tiền.

- **Đơn ăn tại chỗ (`DINE_IN`):**
  ```json
  {
    "orderType": "DINE_IN",
    "tableNumber": "B05",
    "paymentMethod": "CASH",
    "note": "Ít cay"
  }
  ```
  *Phương thức thanh toán:* `CASH` hoặc `BANK_TRANSFER`.

- **Đơn giao hàng (`DELIVERY`):**
  ```json
  {
    "orderType": "DELIVERY",
    "recipientName": "Nguyễn Văn A",
    "shippingPhone": "0900000004",
    "shippingAddress": "123 Đường ABC, Phường 1, Quận 1",
    "paymentMethod": "COD"
  }
  ```
  *Phương thức thanh toán:* `COD` hoặc `BANK_TRANSFER`.

### Vòng đời trạng thái đơn hàng
```
[PENDING] ──► [CONFIRMED] ──► [PROCESSING] ──(DINE_IN)──────────► [COMPLETED]
    │              │                │
    │              │                └──(DELIVERY)──► [SHIPPING] ──► [COMPLETED]
    │              │                                     │
    └──────────────┴─────────────────────────────────────┴──────► [CANCELLED]
```
- Khách hàng chỉ được hủy đơn khi ở trạng thái `PENDING`.
- Nhân viên có quyền hủy đơn ở `PENDING`, `CONFIRMED` hoặc `PROCESSING`.
- Khi đơn chuyển sang `CANCELLED`, hệ thống tự động hoàn lại tồn kho trong cùng database transaction.

---

## 6. Kiểm thử

- **Unit & Architecture Test (không yêu cầu Docker):**
  ```sh
  ./mvnw test -Dtest="!*IntegrationTest,!DatabaseDesignTests"
  ```
  *Kiểm tra nghiệp vụ, bảo mật MockMvc và kiểm tra quy tắc phân tầng bằng ArchUnit ([`ArchitectureTest.java`](file:///src/test/java/org/example/ArchitectureTest.java)).*

- **Toàn bộ Test Suites (yêu cầu Docker daemon cho Testcontainers):**
  ```sh
  ./mvnw test
  ```

- **Kiểm thử kịch bản API tự động (Black-box Test):**
  ```sh
  python -X utf8 scripts/test-endpoints.py
  ```

- **Đo tải & Báo cáo bảo mật:**
  - Kịch bản k6 trên Kaggle CPU: [kaggle/results/phase1-baseline/README.md](kaggle/results/phase1-baseline/README.md).
  - Đánh giá OWASP ZAP & kiểm tra phân quyền BOLA: [docs/security-report.md](docs/security-report.md).

---

## 7. Tài liệu kỹ thuật chi tiết

| Tài liệu | Đường dẫn | Nội dung chính |
| :--- | :--- | :--- |
| **Kiến trúc hệ thống** | [docs/architecture-single-restaurant.md](docs/architecture-single-restaurant.md) | Phân tầng theo nhiệm vụ, sequence diagrams tạo đơn & hủy đơn, quy tắc transaction |
| **Thiết kế CSDL** | [docs/database-design.md](docs/database-design.md) | Schema 7 bảng MySQL, khóa ngoại, chỉ mục, snapshot giá và múi giờ UTC |
| **Đặc tả Use Cases** | [docs/Project KTPM.md](<docs/Project KTPM.md>) | Đặc tả chi tiết 18 use cases (UC01–UC18), actors, điều kiện tiên quyết và mã lỗi |
| **Báo cáo Bảo mật** | [docs/security-report.md](docs/security-report.md) | Kết quả quét lỗ hổng OWASP ZAP và kiểm thử phân quyền BOLA |

---

# Phase 2

## Kiến trúc tổng thể

<p align="center">
  <img src="docs/phase2/architecture.png" width="420" alt="Nginx chuyển yêu cầu đến Spring Boot. Đơn hàng đi qua Queue trước khi vào Service. Service dùng Redis và truy cập MySQL qua Repository.">
</p>

<p align="center">
  <a href="docs/phase2/architecture.mmd">Mã Mermaid</a> · <a href="compose.scale.yaml">Cấu hình triển khai với Nginx</a>
</p>

## 8. Các kịch bản kiểm thử

Mức tải `50 → 200 → 500` nghĩa là số người dùng ảo tăng dần qua ba mức trong 3 phút. Với các đợt gửi đồng thời, khách bắt đầu thao tác cùng lúc.

### 8.1 Đọc dữ liệu và đăng nhập

| Mã | Kịch bản | Thao tác mô phỏng | Mức tải |
|---|---|---|---|
| R1 | Duyệt thực đơn | Xem danh sách món, lọc theo danh mục, tìm kiếm, mở chi tiết món và xem giỏ hàng. | 50 → 200 → 500 |
| R2 | Xem đơn cá nhân | Khách mở lịch sử rồi chọn một đơn để xem chi tiết. Mỗi khách có khoảng 25 đơn cũ. | 50 → 200 → 500 |
| R3 | Xem hàng đợi | Nhân viên chuyển trang trong danh sách đơn chờ xác nhận (`PENDING`). | 100 → 300 → 500 |
| R4 | Xem giỏ đã có món | Mỗi khách mở giỏ hàng đã nạp sẵn 5–10 món. | 50 → 200 → 500 |
| L1 | Đăng nhập cùng tài khoản | Dùng chung một tài khoản để đăng nhập, xen kẽ xem thực đơn, tìm món và xem giỏ. | 50 → 200 → 500 |
| L2 | Đăng nhập nhiều tài khoản | Lặp lại các thao tác của L1 với 2.000 tài khoản khác nhau. | 50 → 200 → 500 |

### 8.2 Đặt đơn và cập nhật giỏ hàng

| Mã | Kịch bản | Thao tác mô phỏng | Mức tải |
|---|---|---|---|
| W1 | Đặt đơn đều đặn | Gửi yêu cầu đặt đơn với tốc độ cố định. | 2 đơn/giây trong 3 phút |
| W2 | Vòng đời đơn hàng | Khách đặt rồi hủy đơn, hoặc nhân viên xác nhận và cập nhật trạng thái đến khi hoàn tất. | 50 → 200 → 500 |
| W3 | Mua món ngẫu nhiên | Mỗi khách chọn món ngẫu nhiên, thêm vào giỏ rồi đặt đơn. | 20 → 80 → 200 |
| W4 | Cùng mua một món | Tất cả khách liên tục đặt cùng một món qua API đặt đơn thông thường `POST /api/orders`. | Lượt 1 từ 50 → 200 → 500<br>Lượt 2 từ 100 → 400 → 1.000 |
| W5 | Đọc và ghi đồng thời | Khách đặt đơn trong khi 20 nhân viên xử lý đơn và 50 khách khác xem lịch sử. | 50 → 200 → 500 khách đặt |
| W6 | Đặt giỏ 10 món | Mỗi khách gửi một yêu cầu đặt đơn từ giỏ đã nạp sẵn 10 món. | 1.000 khách cùng lúc |
| W8 | Gửi lại yêu cầu đặt đơn | Mỗi khách gửi hai yêu cầu cho cùng một đơn với cùng `Idempotency-Key`. Kiểm tra có đơn trùng hay không. | 1.000 khách cùng lúc, 2.000 yêu cầu |
| W9 | Sửa giỏ liên tục | Khách thêm món, thay đổi số lượng rồi xóa món khỏi giỏ. | 50 → 200 → 500 |

### 8.3 Kiểm tra tính đúng đắn khi có tranh chấp

| Mã | Kịch bản | Điều cần kiểm tra | Mức tải và số lượt |
|---|---|---|---|
| C1 | Tranh mua 50 suất | Đối chiếu số suất bán được, tồn kho còn lại và số khách nhận thông báo hết hàng. | 500 khách cùng mua một món còn 50 suất |
| C2 | Bán vượt kho | Kiểm tra số suất đã bán và số lượng còn lại sau mỗi lượt. | 20 khách tranh 5 suất, lặp 3 lần |
| C2 | Hủy đơn hai lần | Gửi đồng thời hai yêu cầu hủy cùng một đơn. Kiểm tra đơn chỉ bị hủy và hoàn kho một lần. | 10 lượt |
| C2 | Thêm món khi đặt đơn | Thêm món đúng lúc đặt đơn. Kiểm tra món vừa thêm có trong đơn hoặc còn trong giỏ. | 30 lượt |

### 8.4 Cấu hình và phương pháp đo

| Hạng mục | Thiết lập ngày 16/12/2026 |
|---|---|
| Phiên bản | Fork `510f641` (trước) và master `26477e1` (sau). Mỗi cặp phiên bản và mức tải chạy một lần, xáo trộn thứ tự với seed `2026`. |
| Máy Kaggle | 4 vCPU Xeon 2,2 GHz, RAM 31 GB, Ubuntu 24.04. OpenJDK 21, MySQL 8.0.46, Redis và k6 1.4.2 chạy chung máy. |
| Máy chủ | Tomcat 200 luồng, Hikari 50 kết nối, JVM 2–6 GB. Nới giới hạn đăng nhập và tắt giới hạn tần suất API trên master. |
| Dữ liệu | 6 danh mục, 18 món, 2.000 tài khoản. R2 và R3 thêm 50.000 đơn. R4, W6 và W8 nạp sẵn giỏ. |
| Mỗi lượt | Tạo lại DB, nạp dữ liệu, xóa cache và hàng đợi thử nghiệm, khởi động JVM mới. Chờ 5 giây sau khi máy chủ sẵn sàng, chạy k6 rồi đối chiếu DB và log. C2 dùng Python để gửi đồng thời. |
| Chỉ số | P50, P95, P99 là thời gian để 50%, 95%, 99% yêu cầu hoàn tất. Đếm đơn mới trong MySQL, lỗi HTTP và deadlock trong log. Kiểm tra tổng tồn kho và số lượng trong các đơn chưa hủy có giữ nguyên hay không. Lấy mẫu CPU và RAM mỗi giây. |

---

## 9. Kết quả đo trước và sau cải tiến

**Master có P95 thấp hơn ở 12/16 lượt đo tải, trong đó 5 lượt dưới 500 ms.** W4 tính hai mức tải. C2 chỉ kiểm tra dữ liệu. P95 của kịch bản gồm mọi yêu cầu trong pha tải, kể cả lỗi. Các bảng dùng dấu chấm phân cách hàng nghìn và dấu phẩy cho phần thập phân.

### 9.1 Đọc dữ liệu và đăng nhập

| Mã | Luồng | P95 trước | P95 sau | Nhanh hơn |
|---|---|---:|---:|---:|
| R1 | Duyệt thực đơn và xem giỏ | 426 ms | **174 ms** | 2,45× |
| R2 | Xem lịch sử và chi tiết đơn | 726 ms | **562 ms** | 1,29× |
| R3 | Nhân viên xem đơn chờ xử lý | 25.622 ms | **270 ms** | 94,90× |
| R4 | Xem giỏ có sẵn 5–10 món | 310 ms | **243 ms** | 1,28× |
| L1 | Đăng nhập cùng tài khoản và duyệt món | 8.259 ms | **448 ms** | 18,44× |
| L2 | Đăng nhập nhiều tài khoản và duyệt món | 8.280 ms | **1.045 ms** | 7,92× |

**Cả 4 luồng đọc đều nhanh hơn.** R1, R3 và R4 đạt mục tiêu P95 dưới 500 ms. R2 còn vượt ngưỡng 62 ms. Hệ số nhanh hơn bằng P95 trước chia cho P95 sau.

Ở L2, master trả HTTP 503 cho **7,7% yêu cầu**. P95 riêng của các yêu cầu thành công là 522 ms.

### 9.2 Đặt đơn liên tục và cập nhật giỏ hàng

| Mã | Luồng | P95 trước | P95 sau | Lỗi trước | Lỗi sau |
|---|---|---:|---:|---:|---:|
| W1 | Đặt đều 2 đơn/giây | 34 ms | 37 ms | — | — |
| W2 | Đặt, hủy và xử lý đơn | 1.638 ms | 2.176 ms | 41,1% | 0,06% |
| W3 | Mua món ngẫu nhiên | 633 ms | 806 ms | 31,7% | 0,01% |
| W4 | Cùng mua một món, 500 khách | 1.568 ms | 1.094 ms | 32,3% | 0% |
| W4 | Cùng mua một món, 1.000 khách | 2.548 ms | 1.943 ms | 32,5% | 0,12% |
| W5 | Vừa đặt đơn vừa đọc | 1.585 ms | 1.546 ms | 24,6% | 0% |
| W9 | Thêm, sửa và xóa món trong giỏ | 859 ms | 621 ms | — | — |

Dấu “—” chỉ số liệu báo cáo không công bố. Để đánh giá lượng đơn xử lý thành công, nhóm đếm số đơn mới trong MySQL rồi chia cho 180 giây chạy tải.

| Mã | Luồng | Đơn/giây trước | Đơn/giây sau | Thông lượng tăng |
|---|---|---:|---:|---:|
| W2 | Đặt, hủy và xử lý đơn | 14,9 | **63,1** | 4,2× |
| W3 | Mua món ngẫu nhiên | 5,3 | **112,4** | 21,2× |
| W4 | Cùng mua một món, 500 khách | 3,4 | **157,7** | 46,4× |
| W4 | Cùng mua một món, 1.000 khách | 3,1 | **170,9** | 55,1× |
| W5 | Vừa đặt đơn vừa đọc | 2,4 | **110,5** | 46,0× |

Ở W2 và W3, P95 tăng nhưng hệ thống lưu được nhiều đơn hơn. Ở W4, khi tăng từ 500 lên 1.000 khách, thông lượng của master chỉ tăng **8,4%** trong khi P95 tăng **77,6%** và có 109 phản hồi HTTP 503. Máy thử có dấu hiệu gần bão hòa ở khoảng 170 đơn/giây.

### 9.3 Một nghìn khách đặt cùng lúc

Mỗi lượt có 1.000 khách. Với W8, hai yêu cầu của cùng một khách chỉ được tạo một đơn. Nhóm đối chiếu số khách có đơn trong MySQL sau khi kết thúc từng lượt.

| Mã | Luồng | Khách có đơn trước | Khách có đơn sau | P95 trước | P95 sau | Nhanh hơn |
|---|---|---:|---:|---:|---:|---:|
| W6 | Mỗi giỏ 10 món | 10 (1%) | **1.000 (100%)** | 8.891 ms | 2.731 ms | 3,26× |
| W8 | Gửi hai lần cùng khóa | 50 (5%) | **1.000 (100%)** | 10.640 ms | 3.373 ms | 3,15× |

Ở W6, 990 khách trên fork gặp xung đột khóa. Ở W8, cả hai bản đều không tạo đơn trùng, nhưng trên master mỗi khách đều có đúng một đơn.

### 9.4 Tính đúng đắn khi có tranh chấp

| Mã | Phép kiểm tra | Trước cải tiến | Sau cải tiến |
|---|---|---|---|
| C1 | 500 khách tranh 50 suất | Bán 18 suất, kho còn 41, lệch 9 suất | Bán đúng 50 suất, kho còn 0, 450 khách nhận thông báo hết hàng |
| C2 | 20 khách tranh 5 suất | Sai tồn kho 3/3 lượt | Bán đúng 5 suất và kho còn 0 cả 3 lượt |
| C2 | Cả hai yêu cầu hủy cùng thành công | 10/10 lượt | **0/10 lượt** |
| C2 | Mất món vừa thêm trong lúc đặt đơn | 30/30 lượt | **0/30 lượt** |

Ở C1, P95 tăng từ 3.338 lên 3.802 ms. Bản fork ghi nhận 482 xung đột khóa. Master xử lý đủ 500 yêu cầu theo số suất còn lại.

### 9.5 Độ trễ đặt đơn, deadlock và sai lệch tồn kho

Mỗi ô ghi **fork → master**. P95 ở đây chỉ tính `POST /api/orders` thành công. Dấu “—” chỉ số liệu chưa được công bố riêng.

| Kịch bản | P95 đặt đơn (ms) | Deadlock | Số món lệch kho | Số đơn vị lệch |
|---|---:|---:|---:|---:|
| W1 · 2 đơn/giây | 37 → 41 | — | — | — |
| W2 · Vòng đời đơn | 1.590 → 2.499 | 47.486 → 0 | 1 → 0 | 8.789 → 0 |
| W3 · Món ngẫu nhiên | — | 37.296 → 10 | 8 → 0 | 10.979 → 0 |
| W4 · 500 khách | 1.922 → 1.617 | 36.610 → 0 | 8 → 0 | 11.287 → 0 |
| W4 · 1.000 khách | 2.764 → 2.520 | 40.868 → 0 | 8 → 0 | 10.261 → 0 |
| W5 · Vừa đặt vừa đọc | — | 31.274 → 0 | 8 → 0 | 8.676 → 0 |

Master trừ kho theo thứ tự mã món và gộp số lượng của cùng một món trong lô. Khóa giỏ khi sửa và kiểm tra trạng thái khi hủy giúp tránh mất món hoặc hoàn kho hai lần.

### 9.6 CPU MySQL khi đọc

| Kịch bản | Fork | Master | Mức giảm | Thay đổi chính |
|---|---:|---:|---:|---|
| R1 · Duyệt món | 91% | 33% | 63,7% | Redis lưu danh sách và chi tiết món |
| R3 · Hàng đợi nhân viên | 339% | 108% | 68,1% | Chỉ mục theo trạng thái và thời gian, gộp truy vấn trùng |

CPU tính theo từng lõi nên có thể vượt 100%. Ở R1, riêng k6 dùng tới 87% CPU trên cùng máy, có thể giới hạn lưu lượng tạo được.

## 10. Đóng góp của từng cải tiến (Ablation Study)

Trong phiên đo riêng gồm 29 lượt, nhóm thay đổi từng cấu hình trên master `26477e1`. Bảng xếp theo thứ tự đóng góp trong báo cáo. Mũi tên chỉ **tắt → bật**. Thông lượng tính bằng đơn/giây ở nhóm W và yêu cầu HTTP thành công/giây ở nhóm R, L.

| Hạng | Cải tiến | Kịch bản | P95 (ms) | Thông lượng | Khi bật |
|---:|---|---|---:|---:|---|
| 1 | Gom đơn theo lô | W4 | 4.838 → 1.258 | 34,3 → 144,7 | **4,22×** thông lượng |
| 2 | Bốn chỉ mục trên `orders` | R3 | 1.234 → 315 | 355 → 1.099 | **3,10×** thông lượng |
| 3 | Cache thực đơn bằng Redis | R1 | 287 → 177 | 1.559 → 2.349 | **1,51×** thông lượng |
| 4 | Cache kết quả xác thực | L1 | 1.065 → 511 | 769 → 963 | HTTP 503 giảm từ 23,5% xuống 0% |
| 5 | `READ COMMITTED` thay cho `REPEATABLE READ` | W5 | 2.340 → 1.638 | 71,1 → 95,0 | Deadlock giảm từ 118 xuống 0 |
| 6 | Giới hạn số lượt băm BCrypt đồng thời | L2 | 1.233 → 1.155 | 436 → 613 | HTTP 503 tăng từ 0% lên 8,4% |
| — | Luồng ảo Java 21 | R1 | 171 → 177 | 2.124 → 2.349 | Chưa thấy lợi ích ổn định |

Ở W4, **4,22×** là tỷ lệ thông lượng khi bật so với khi tắt gom lô trên master. Mức **55,1×** ở mục 9.2 so sánh toàn bộ master với fork ở tải 1.000 khách. Không có lượt đối chứng bật/tắt RabbitMQ để xác định đóng góp riêng của RabbitMQ.

<details>
<summary>Các lượt đo bổ sung và giới hạn của kết quả</summary>

| Thay đổi so với master đầy đủ | Kịch bản | Kết quả khi thay đổi |
|---|---|---|
| Tắt gom lô, giữ giới hạn 32 giao dịch | W3, W4 | W3 giảm từ 106,1 xuống 59,8 đơn/s. W4 có 2.929 phản hồi 503 (10,7%). |
| Tắt gom lô, nới giới hạn lên 10.000 | W3, W4 | W3 còn 57,9 đơn/s. W4 còn 40,5 đơn/s và có 635 phản hồi 503 (2,9%). |
| Tắt gom lô | W6 | Trang 11 ghi 938 phản hồi 503 khi giữ giới hạn và 927 khi nới giới hạn. Trang 13 ghi 47% khách bị từ chối. Cần đối chiếu dữ liệu gốc trước khi kết luận tỷ lệ khách bị từ chối. |
| Bỏ bốn chỉ mục | R2, R3, W5 | CPU MySQL ở R3 tăng từ 103% lên 263%. R2 có P95 giảm từ 644 xuống 515 ms với khoảng 25 đơn/khách. W5 giảm từ 95,0 xuống 93,4 đơn/s. |
| Tắt cache thực đơn | R1, L1 | CPU MySQL ở R1 tăng từ 34% lên 63%. Thông lượng L1 giảm từ 963 xuống 894 yêu cầu/s. |
| Tắt cache xác thực | L2 | Tỷ lệ HTTP 503 tăng từ 8,4% lên 23,7%. |
| Bỏ giới hạn băm | L1, L2 | P95 của L1 giảm từ 511 xuống 502 ms. P95 riêng yêu cầu thành công ở L2 tăng từ 672 lên 1.233 ms. |
| Dùng lại `REPEATABLE READ` | W4 | Số deadlock tăng từ 0 lên 214. |
| Tắt luồng ảo | L1, W4 | P95 của L1 giảm từ 511 xuống 443 ms, W4 từ 1.258 xuống 1.083 ms. |

Mỗi cấu hình chỉ chạy một lượt. Báo cáo lưu ý chênh lệch dưới khoảng 10% có thể do nhiễu. Phép đo này chưa tách riêng tác động của việc khóa dòng và thời điểm trừ kho.

</details>

*Nguồn* — Báo cáo Thí nghiệm A ngày 16/12/2026, trang 1–4 về phương pháp, 5–8 về so sánh fork với master và 9–13 về đóng góp của từng cải tiến. Hệ số tính từ số liệu đã làm tròn.

## 11. Design pattern theo luồng

| Luồng | API | Pattern | Lý do áp dụng | Tác dụng |
|---|---|---|---|---|
| R1 · Xem thực đơn | `GET /api/foods`, `GET /api/foods/{id}` | [Cache-Aside](src/main/java/org/example/service/FoodService.java) với Redis | Nhiều khách xem cùng thực đơn trong khi giá và mô tả ít thay đổi. | Chỉ đọc MySQL khi chưa có kết quả trong cache. |
| L1, L2 · Đăng nhập | `POST /api/auth/token`, `POST /api/auth/register` | [Bulkhead](src/main/java/org/example/platform/security/HashingBulkhead.java#L50) | Nhiều phép băm BCrypt cùng lúc có thể chiếm hết CPU và làm chậm các API khác. | Tối đa 4 phép băm chạy cùng lúc trên các luồng `bcrypt-N` riêng, các API khác vẫn có CPU. Hàng đợi băm đầy hoặc chờ quá 1 giây thì [trả ngay `503 LOGIN_BUSY`](src/main/java/org/example/controller/AuthErrors.java#L41-L45) kèm `Retry-After`. |
| Chống dò mật khẩu | `POST /api/auth/token`, `POST /api/auth/register` | [Gateway Offloading](deploy/nginx.conf#L13-L20) và [Throttling theo email và IP](src/main/java/org/example/platform/security/LoginRateLimiter.java#L77-L91) | Các lượt thử mật khẩu có thể đến từ nhiều IP hoặc nhắm vào nhiều tài khoản. | Nginx chặn theo IP trước khi request vào JVM. Backend chỉ tính lượt sai mật khẩu, theo cặp email + IP và theo riêng email, nên người khác không khóa được tài khoản của chủ. |
| Giới hạn API tốn tài nguyên | `POST /api/orders`, `/api/cart/**`, `GET /api/orders/**`, `GET /api/foods/search` | [Throttling theo tài khoản](src/main/java/org/example/platform/security/ApiRateLimitFilter.java) | Một khách gửi quá nhiều yêu cầu có thể làm chậm các khách khác. | Đếm sau bước xác thực JWT, vượt quota trả `429` mà không chạm DB. Redis lỗi thì cho request đi tiếp để không dừng đặt món. |
| W1–W6 · Đặt đơn | `POST /api/orders` | [Bulkhead và Queue-Based Load Leveling](src/main/java/org/example/service/CheckoutCoordinator.java) | Đơn dồn dập có thể làm cạn kết nối MySQL và tăng tranh chấp khóa. | Mặc định, 4 worker riêng lấy đơn từ hàng đợi trong JVM, nên đặt đơn chiếm tối đa 4 kết nối DB. Khi tắt gom lô, [Semaphore](src/main/java/org/example/service/CheckoutAdmission.java) giới hạn số yêu cầu đặt đơn xử lý đồng thời (mặc định 32). |

Các lượt đo ở mục 9 nới giới hạn đăng nhập và tắt giới hạn API (mục 8.4), nên không có số đo cho Gateway Offloading và Throttling. Số đo riêng của hai pattern này nằm ở [kaggle/results/phase2-rate-limiting](kaggle/results/phase2-rate-limiting/README.md), thiết kế ở [ADR-08](docs/phase2/ADR-08-rate-limiting.md).

## 12. Kỹ thuật tối ưu theo luồng

| Luồng | API | Kỹ thuật | Lý do áp dụng | Tác dụng |
|---|---|---|---|---|
| R1 · Tìm món | `GET /api/foods/search` | [Request Coalescing](src/main/java/org/example/controller/FoodController.java) | Nhiều khách có thể tìm cùng từ khóa và bộ lọc một lúc. | Các lượt tìm giống nhau đến cùng lúc trên một máy chủ dùng chung một truy vấn. |
| R2 · Lịch sử đơn | `GET /api/orders` | [Batch Fetching](src/main/java/org/example/entity/Order.java), [DTO Projection và Slice](src/main/java/org/example/repository/OrderReadRepository.java) | Tải món theo từng đơn dễ gây N+1 truy vấn. Nút “Xem thêm” không cần tổng số đơn. | Bản đầy đủ tải món theo nhóm. Chế độ `history` trả tóm tắt và bỏ truy vấn đếm. |
| R2 · Chi tiết đơn | `GET /api/orders/{orderId}` | [Fetch Join](src/main/java/org/example/repository/OrderRepository.java) | Màn hình chi tiết luôn cần cả thông tin đơn và danh sách món. | Lấy đơn và các món trong một truy vấn. |
| R3 · Hàng đợi nhân viên | `GET /api/orders?status=PENDING` | [Composite Index](src/main/resources/db/schema.sql#L103-L106), [Request Coalescing](src/main/java/org/example/controller/OrderController.java) | Nhiều nhân viên cùng làm mới danh sách đơn chờ, sắp xếp theo thời gian. | Lọc đơn theo trạng thái, ưu tiên đơn mới nhất và gộp các lượt đọc cùng trang, cùng bộ lọc. |
| R1, R4 · Xem giỏ | `GET /api/cart` | [DTO Projection và LEFT JOIN](src/main/java/org/example/repository/CartRepository.java) | Giỏ nhiều món dễ phát sinh thêm một truy vấn cho mỗi món. | Đọc giỏ, số lượng và thông tin món trong một truy vấn. |
| W1–W6 · Đặt đơn | `POST /api/orders` | [Micro-batching](src/main/java/org/example/service/CheckoutCoordinator.java) | Mỗi đơn đặt riêng giữ khóa hàng món tới lúc COMMIT, nên các đơn tranh nhau vài hàng món. | Mỗi worker gom tối đa 32 đơn vào một transaction, trừ kho một lần mỗi món cho cả lô và COMMIT một lần. |
| W8 · Gửi lại đơn | `POST /api/orders` | [Idempotency Key](src/main/java/org/example/service/IdempotentCheckoutService.java) | Khách có thể gửi lại yêu cầu khi đơn đã tạo nhưng chưa nhận được phản hồi. | Cùng khách gửi lại cùng khóa và nội dung sẽ nhận lại đơn đã tạo. |
| W9, C2 · Sửa giỏ | UC10–UC12 (mục 4) | [Pessimistic Locking](src/main/java/org/example/service/CartService.java) | Khi đặt đơn, thao tác xóa giỏ có thể xóa cả món vừa thêm. | Khóa giỏ theo khách để tránh mất món khi vừa sửa giỏ vừa đặt đơn. |
| W4, C1, C2 · Tranh mua một món | `POST /api/orders` | [Cập nhật tồn kho có điều kiện](src/main/java/org/example/repository/FoodRepository.java) | Hai khách có thể cùng thấy suất cuối nếu kiểm tra và trừ kho ở hai bước riêng. | Chỉ trừ kho khi món còn bán và đủ số lượng. |
| W2, W5, C2 · Đổi trạng thái và hủy đơn | UC15–UC17 (mục 4) | [Khóa dòng và kiểm tra chuyển trạng thái](src/main/java/org/example/service/OrderService.java) | Hai yêu cầu đồng thời có thể cùng thấy đơn ở trạng thái chờ xác nhận. | Chặn chuyển trạng thái không hợp lệ và tránh hoàn kho hai lần. |
