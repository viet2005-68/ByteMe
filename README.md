# ByteMe — Hệ thống Đặt đồ ăn (Restaurant Ordering Backend)

Backend REST API đặt món cho nhà hàng phục vụ một cơ sở duy nhất, hỗ trợ ăn tại chỗ (`DINE_IN`) và giao hàng tận nơi (`DELIVERY`).

- **Ngôn ngữ & Nền tảng:** Java 21, Spring Boot 3.5.16, MySQL 8.4, Spring Data JPA, Spring Security (JWT RS256), Redis cho cache thực đơn và RabbitMQ cho Flash Sale.
- **Tài liệu API:**
  - Swagger UI: http://localhost:8080/swagger-ui/index.html
  - Đặc tả OpenAPI 3.0: http://localhost:8080/openapi.yaml
- **Tài liệu thiết kế chi tiết:** Xem thư mục [docs/](docs/).

---

## 1. Tính năng chính

- **Xác thực & Phân quyền (RBAC):** Đăng ký tài khoản, đăng nhập cấp token JWT bất đối xứng (RS256), in-memory rate limiting tại Filter chống brute-force. Ba vai trò độc lập:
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
- [**`config`** & **`platform`**](file:///src/main/java/org/example/platform): Cấu hình Spring Security, JWT RS256, BCrypt, bộ lọc IP rate limiter.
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

# Khởi chạy MySQL, Redis, RabbitMQ và backend
docker compose up --build -d

# Nạp dữ liệu mẫu vào MySQL (chạy một lần)
docker compose exec mysql sh -c 'mysql -u"$MYSQL_USER" -p"$MYSQL_PASSWORD" "$MYSQL_DATABASE" < /opt/byteme/seed.sql'
```

#### Cách 2: Chạy trực tiếp trên máy host (Local JVM)
1. Chạy các container MySQL, Redis và RabbitMQ:
   ```sh
   docker compose up -d mysql redis rabbitmq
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

Khi chạy trên máy host, backend mặc định kết nối Redis qua `localhost:6379`.
Nếu đổi cổng publish `REDIS_PORT` trong Compose, đặt `SPRING_DATA_REDIS_PORT`
tương ứng cho JVM. Các backend cùng môi trường dùng chung Redis và cache prefix.
RabbitMQ mặc định ở `localhost:5672`. Nếu đổi `RABBITMQ_PORT` trong Compose, đặt
`SPRING_RABBITMQ_PORT` tương ứng khi chạy JVM. Khi đổi thông tin RabbitMQ, cung cấp
`RABBITMQ_USERNAME` và `RABBITMQ_PASSWORD` cho cả broker và backend.

Nếu database đã ở Pha 2 và có dữ liệu, áp dụng [migration V5](src/main/resources/db/migration/V5__flash_sales.sql) và [migration V6](src/main/resources/db/migration/V6__customer_notifications.sql) trước khi chạy phiên bản có Flash Sale và thông báo. Nếu đã áp dụng V5, chạy lệnh cho V6.

```sh
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' < src/main/resources/db/migration/V5__flash_sales.sql
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' < src/main/resources/db/migration/V6__customer_notifications.sql
```

Áp dụng thêm [migration V7 theo hướng dẫn báo cáo bán hàng](#86-cqrs-cho-báo-cáo-bán-hàng-người-2) để nạp báo cáo từ các đơn hiện có.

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
| **UC02** | POST | `/api/auth/token` | Public | Đăng nhập, nhận accessToken JWT và refreshToken |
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
| **UC18** | GET | `/api/orders?status=&orderType=&page=&size=` | CUSTOMER / EMPLOYEE | Tra cứu lịch sử cá nhân hoặc hàng đợi của nhân viên |

Khách hàng có thể gọi `GET /api/orders?view=history&page=0&size=10` để xem
lịch sử cá nhân. Mỗi dòng gồm `id`, `orderType`, `status`, `createdAt`, `updatedAt`
và `totalAmount` theo giá tại thời điểm đặt. Có thể lọc theo `status` và `orderType`.
Máy chủ lấy thêm một dòng để xác định `hasNext` và chỉ trả tối đa `size` dòng.
Nếu `hasNext` là `true`, gọi trang kế tiếp với cùng bộ lọc và kích thước trang.
Khi cần tổng số đơn `totalElements` hoặc danh sách món, dùng `view=full`.
Nhân viên gọi `view=history` sẽ nhận HTTP 403.

Nhân viên có thể gọi `GET /api/orders?status=PENDING&page=0&size=10&view=summary`
để xem hàng đợi. Mỗi đơn chỉ gồm `id`, `orderType`, `status`, `tableNumber`,
`createdAt` và `updatedAt`. Bộ lọc, thứ tự và `totalElements` giống chế độ đầy đủ.
Gọi `GET /api/orders/{orderId}` khi cần xem món và tổng tiền. Bỏ `view` hoặc
dùng `view=full` để lấy danh sách đầy đủ như trước. Khách hàng gọi `view=summary`
sẽ nhận HTTP 403.

Nếu giao diện nhân viên chỉ cần nút “Xem thêm”, gọi
`GET /api/orders?status=PENDING&page=0&size=10&view=queue`. Các trường của đơn
giống `summary`. Máy chủ lấy thêm một dòng để trả `hasNext` và bỏ truy vấn đếm.
Khách hàng gọi `view=queue` sẽ nhận HTTP 403.

Các lượt xem hàng đợi giống nhau và các lượt tìm món giống nhau đang diễn ra
trên cùng một instance dùng chung truy vấn. Khóa gồm chế độ, bộ lọc và trang.
Mỗi lượt chờ tối đa 4 giây để nhận kết quả từ lượt đang chạy. Kết quả không được
lưu lại sau khi truy vấn hoàn tất. Hàng đợi hiện dùng chung cho nhân viên một
nhà hàng. Nếu phân quyền theo chi nhánh, cần thêm chi nhánh vào cả truy vấn và khóa.
Giỏ hàng và lịch sử khách hàng được đọc riêng theo tài khoản.

Tìm chuỗi con vẫn là mặc định, ví dụ `GET /api/foods/search?q=gà`.
Để tìm theo từ, gọi `GET /api/foods/search?q=phở&match=words&page=0&size=10`.
MySQL FULLTEXT chọn món khớp ít nhất một từ được lập chỉ mục trong tên hoặc
mô tả, sắp xếp theo mã món. Từ dừng và từ ngắn như “gà” hoặc “bò” có thể
bị bỏ qua. Dùng `match=contains` để tìm chuỗi con hoặc từ ngắn. Với DB đã có,
chạy [migration V10](src/main/resources/db/migration/V10__food_word_search.sql)
một lần trước khi dùng `match=words`. DB mới dùng schema.sql đã có chỉ mục.

`GET /api/foods`, `GET /api/foods/search`, `GET /api/flash-sales` và
`GET /api/reports/sales/daily` hỗ trợ `page` và `size`. Ví dụ,
`GET /api/foods?categoryId=2&page=0&size=20` trả tối đa 20 món trong danh mục 2.
Khi gửi một trong hai tham số, giá trị mặc định của tham số còn lại là `page=0`
hoặc `size=20`. `size` từ 1 đến 100. Body là mảng JSON và header `X-Total-Count`
chứa tổng số bản ghi khớp bộ lọc, kể cả khi trang trả về mảng rỗng. Bỏ cả hai
tham số để lấy toàn bộ kết quả như trước.

Ngoài 18 use case: `POST /api/auth/refresh` (đổi refresh token lấy access token mới) và
`POST /api/auth/logout` (thu hồi refresh token), xem mục 8.2.2.

---

## 5. Quy trình Đặt hàng & Vòng đời đơn

### Tạo đơn hàng (`POST /api/orders`)

Checkout hỗ trợ header tùy chọn `Idempotency-Key` (1–128 ký tự ASCII hiển thị). Retry cùng khách, khóa và thông tin đặt trả cùng đơn với trạng thái hiện tại, kể cả khi giỏ đã đổi. Dùng lại khóa với thông tin khác trả `409 IDEMPOTENCY_KEY_REUSED`. Chỉ lần thành công mới giữ khóa; nếu checkout rollback có thể thử lại. Không tự động hết hạn khóa.

Checkout có `Idempotency-Key` chạy transaction riêng, với tối đa 32 transaction đồng thời và 500 request chờ tối đa 4 giây theo mặc định. Điều chỉnh bằng `CHECKOUT_MAX_CONCURRENCY`, `CHECKOUT_QUEUE_SIZE`, `CHECKOUT_MAX_WAIT`. Checkout không có khóa dùng bộ gom lô và hàng đợi riêng (mặc định 4 worker, 2.000 request chờ tối đa 5 giây); khi tắt batching, đường này dùng giới hạn `CHECKOUT_*`. Hai giới hạn áp dụng riêng từng backend và cùng chia sẻ pool DB, nên cần tính tổng số kết nối khi cấu hình. Khi quá tải API trả `503 CHECKOUT_BUSY` kèm `Retry-After: 1`; client nên retry có backoff và giữ nguyên `Idempotency-Key`.

Với database hiện có, áp dụng [migration V8](src/main/resources/db/migration/V8__checkout_idempotency.sql) trước khi dùng header này.

```sh
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' < src/main/resources/db/migration/V8__checkout_idempotency.sql
```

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
| **Thiết kế CSDL** | [docs/database-design.md](docs/database-design.md) | Schema MySQL, khóa ngoại, chỉ mục, snapshot giá và múi giờ UTC |
| **Đặc tả Use Cases** | [docs/Project KTPM.md](<docs/Project KTPM.md>) | Đặc tả chi tiết 18 use cases (UC01–UC18), actors, điều kiện tiên quyết và mã lỗi |
| **Báo cáo Bảo mật** | [docs/security-report.md](docs/security-report.md) | Kết quả quét lỗ hổng OWASP ZAP và kiểm thử phân quyền BOLA |

## 8. Pha 2 — Cải tiến hiệu năng và nhất quán dữ liệu

Mục tiêu: P95 luồng xem thực đơn dưới 500 ms ở 500 VU; sửa 5 lỗi đồng thời trên luồng ghi; có số đo trước/sau trên cùng cấu hình Kaggle CPU (4 vCPU, 30 GB RAM).

### 8.1 Nhất quán luồng ghi (Người 3 — mũi E)

Sửa 5 lỗi đồng thời ghi trong `docs/architecture-single-restaurant.md`: lost update tồn kho, hủy đơn hoàn hai lần, admin ghi đè tồn kho, món bị mất giữa thêm giỏ và checkout, deadlock checkout.

**Giải pháp chính:**
- Trừ kho nguyên tại: `SELECT ... FOR UPDATE` trên món, duyệt theo mã món tăng dần, flush ngay trước khi chèn `order_items` → không bán vượt kho, không deadlock (`service/FoodService.java`, `repository/FoodService.java` → `repository/FoodRepository.java`, `service/OrderService.java`).
- Hủy đơn có điều kiện: `UPDATE orders SET status='CANCELLED' ... WHERE id=? AND status IN (...)` chỉ hoàn kho khi đúng 1 dòng đổi → không hoàn hai lần (`repository/OrderRepository.java`, `service/OrderService.java`).
- `@Version` trên `Food` + cột `version`: sửa đồng thời bị từ chối bằng `409 CONCURRENT_UPDATE` (`entity/Food.java`, `common/GlobalErrors.java`, `db/schema.sql`, `db/migration/V2__phase2_consistency.sql`).
- Khóa hàng giỏ khi thêm món/checkout → món không bị mất giữa hai tác thao tác (`repository/CartRepository.java`, `service/CartService.java`).
- Tinh chỉnh runtime (đo riêng): virtual threads Java 21, Hikari pool 50 (`application.yml`).

**Bằng chứng test:** các lớp trong `src/test/java/org/example/consistency/` (Testcontainers + `ExecutorService`) **fail trên tag `phase1-final`** và **pass sau khi sửa** — xem `docs/phase2/ADR-03-nhat-quan-luu-ghi.md` và `kaggle/results/phase2-consistency/`.

### 8.2 Auth, độ sẵn sàng và bảo mật (Người 4, mũi A, B)

Mục tiêu: bão login không kéo chậm luồng đọc; quá tải thì trả lỗi nhanh thay vì treo; xử lý SEC-01, SEC-02, SEC-05.

- **Bulkhead BCrypt** (`platform/security/HashingBulkhead.java`): phép băm chạy trên pool platform thread riêng, tối đa bằng số vCPU, để luồng đọc thực đơn vẫn có CPU; hàng đợi đầy thì trả `503 LOGIN_BUSY` + `Retry-After`. Cấu hình bằng `AUTH_LOGIN_HASH_CONCURRENCY`, `AUTH_LOGIN_HASH_QUEUE`, `AUTH_LOGIN_HASH_MAX_WAIT`. BCrypt giữ cost 10.
- **Rate limiter** (`InMemoryLoginStore`): `ConcurrentHashMap.compute` thay `synchronized` toàn cục.
- **Timeout:** Hikari chờ kết nối 3 s, transaction 10 s, Tomcat `max-connections`/`accept-count`. Hết tài nguyên thì trả `503 SERVICE_UNAVAILABLE`.
- **Bảo mật:** swagger-ui 5.36.0, header CSP trên mọi response, profile `prod` (`SPRING_PROFILES_ACTIVE=prod`) tắt Swagger, `/error` trả body lỗi chuẩn.
- **Mở rộng ngang:** `docker compose -f compose.yaml -f compose.scale.yaml up --build` chạy 2 backend sau Nginx, rate limiter dùng chung qua Redis (`AUTH_LOGIN_STORE=redis`).

Số đo local (Kaggle còn chờ): khi 100 luồng login chạy song song, browse P95 giảm từ 9,9 s xuống 430 ms. Xem `docs/phase2/ADR-04-auth-do-san-sang-bao-mat.md` và `kaggle/results/phase2-auth-resilience/`.

### 8.2.1 Rate limiting hai lớp

Chi tiết: `docs/phase2/ADR-08-rate-limiting.md`.

- **Gateway (Nginx, `deploy/nginx.conf`):** chặn theo IP trước khi request vào JVM. Đăng nhập/đăng ký 1 r/s, tìm kiếm 10 r/s, các API khác 50 r/s; `/api/orders` và `/api/cart` thêm giới hạn theo token. `/actuator/*` (trừ health) bị chặn.
- **Backend:** đăng nhập chỉ tính lượt sai mật khẩu (10 lần mỗi cặp email + IP, 50 lần mỗi email); đăng ký 5 lần/giờ mỗi IP; đặt đơn 10, sửa giỏ 60, đọc đơn 120 lần/phút mỗi tài khoản; tìm kiếm 60 lần/phút mỗi IP. Vượt quota trả `429` + `Retry-After`.
- Khi đo tải từ một IP, đặt `API_RATE_LIMIT_ENABLED=false` (bộ chạy benchmark đã đặt sẵn).

### 8.2.2 Refresh token

Chi tiết: `docs/phase2/ADR-09-refresh-token.md`.

- `POST /api/auth/token` trả thêm `refreshToken` (sống 14 ngày). `POST /api/auth/refresh` đổi refresh token lấy access token mới mà không cần mật khẩu, nên không chạy BCrypt. `POST /api/auth/logout` thu hồi refresh token và luôn trả `204`.
- DB chỉ lưu SHA-256 của token. Mỗi lần refresh cấp token mới và vô hiệu token cũ. Gửi lại token đã dùng thì cả phiên bị thu hồi. Một phiên dài tối đa 30 ngày kể từ lần đăng nhập bằng mật khẩu.
- Cấu hình: `AUTH_REFRESH_TOKEN_TTL`, `AUTH_REFRESH_TOKEN_MAX_LIFETIME`, `AUTH_REFRESH_TOKEN_CLEANUP_INTERVAL`.
- Đo local (500 VU, 4 CPU): khi client dùng refresh thay cho đăng nhập lại, lỗi giảm từ 9,99 % (`503 LOGIN_BUSY`) xuống 0 %, P95 từ 798 ms xuống 533 ms. Kịch bản Kaggle: `kaggle/k6/mixed-refresh.js`.

### 8.3 Chạy thử nghiệm

- **Unit & Architecture Test (không yêu cầu Docker):**
  ```sh
  ./mvnw test -Dtest="!*IntegrationTest,!DatabaseDesignTests"
  ```
- **Test nhất quán luồng ghi (yêu cầu Docker/Testcontainers):**
  ```sh
  ./mvnw test -Dtest='org.example.consistency.*'
  ```
- **Kiểm thử tải trên Kaggle CPU:** kịch bản k6 mới trong `kaggle/script/`, số liệu lưu `kaggle/results/phase2-<tên>/`.
- **Login + browse song song:** `k6 run scripts/k6/login-browse.js` (cần nới `AUTH_LOGIN_EMAIL_LIMIT`, `AUTH_LOGIN_IP_LIMIT`).
- **Hàng đợi nhân viên (R3)** dùng cùng tài khoản nhân viên cho mọi người dùng ảo.
  Trên máy thử riêng, nạp dữ liệu R3 của thí nghiệm A và chạy backend với
  `API_RATE_LIMIT_ENABLED=false` để đo truy vấn. Chạy lần lượt hai lệnh trên cùng dữ liệu.
  Chỉ số `queue_body_bytes` đo số byte trung bình của phần thân phản hồi thành công.
  ```sh
  k6 run -e ORDER_VIEW=full kaggle/k6/staff-queue.js
  k6 run -e ORDER_VIEW=summary kaggle/k6/staff-queue.js
  ```

### 8.4 Flash Sale (Người 2)

| Method | Endpoint | Quyền | Kết quả |
| --- | --- | --- | --- |
| GET | `/api/flash-sales` | Public | Xem chương trình đang mở và quota còn lại tại thời điểm đọc |
| POST | `/api/flash-sales` | ADMIN | Tạo sale cho một món với giá, quota và thời gian bắt đầu/kết thúc |
| POST | `/api/flash-sales/{saleId}/order-requests` | CUSTOMER | Đặt một suất với thông tin bàn hoặc giao hàng, kèm `Idempotency-Key` |
| GET | `/api/flash-sale-order-requests/{id}` | CUSTOMER sở hữu yêu cầu | Xem `PENDING`, `SUCCEEDED` kèm `orderId` hoặc `REJECTED` kèm lý do |

- **Queue-Based Load Leveling** dùng RabbitMQ giữ các yêu cầu khi lưu lượng tăng đột biến. Mỗi backend mặc định chạy hai worker (`FLASH_SALE_WORKERS`). MySQL chốt quota, tồn kho, giá sale và đơn trong cùng một giao dịch.
- **Asynchronous Request-Reply** trả `202 Accepted`, `Location` và `Retry-After` cho yêu cầu đang chờ. Khách có thể tra kết quả qua `Location`. Yêu cầu nhận trong khung giờ sale có thể được xử lý sau khi sale đóng.
- **Transactional Outbox** lưu yêu cầu cùng bản ghi cần phát trong MySQL rồi chuyển sang RabbitMQ khi broker hoạt động. Gửi lại cùng khóa và thông tin trả về yêu cầu đã lưu. Worker xử lý lại thông điệp mà vẫn chỉ tạo tối đa một đơn.

Mỗi yêu cầu mua một suất. Khi hủy đơn thành công, hệ thống hoàn tồn kho theo luồng đơn hàng và giữ nguyên quota đã dùng của chương trình. Lỗi kỹ thuật vượt số lần thử đưa thông điệp sang `byteme.flash-sale.orders.dead`. Yêu cầu vẫn `PENDING` cho đến khi vận hành xử lý lỗi và phát lại thông điệp vào `byteme.flash-sale.orders`.

Chạy `./mvnw test -Dtest=FlashSaleIntegrationTest` với Docker để kiểm tra tranh mua 50 suất bằng 200 yêu cầu và phục hồi sau khi RabbitMQ gián đoạn. Script benchmark đọc hiện có tắt Flash Sale, thông báo và báo cáo bán hàng để chạy đúng workload đã dùng trước đó.

### 8.5 Thông báo trong app (Người 2)

Khách nhận thông báo khi có kết quả Flash Sale và khi đơn hàng đổi trạng thái. Khách có thể tích hợp hai API sau vào màn hình thông báo.

| Method | Endpoint | Kết quả |
| --- | --- | --- |
| GET | `/api/notifications?page=0&size=20` | Danh sách thông báo của khách đang đăng nhập, mới nhất trước. `readAt` rỗng khi chưa đọc. |
| PUT | `/api/notifications/{id}/read` | Đánh dấu đã đọc, trả `204`. Gọi lại giữ thời điểm đọc lần đầu. ID của khách khác trả `404`. |

**Publisher–Subscriber** dùng topic exchange `byteme.order-events`. Hàng đợi `byteme.customer-notifications` đăng ký `orders.status.*` và `flash-sale.result.*`. Bên nhận khác có thể bind hàng đợi riêng vào cùng exchange.

**Transactional Outbox** ghi sự kiện trong giao dịch cập nhật đơn hoặc kết quả Flash Sale. Relay đọc các sự kiện đã commit và xóa từng bản ghi sau khi RabbitMQ xác nhận đã định tuyến. Worker lưu hộp thư theo ID sự kiện, giúp phát lại an toàn và giữ nguyên dấu đã đọc. Worker ngừng hoạt động tạm thời có thể xử lý tiếp sau khi chạy lại. Thông điệp vượt số lần thử nằm trong `byteme.customer-notifications.dead` để vận hành kiểm tra và phát lại.

### 8.6 CQRS cho báo cáo bán hàng (Người 2)

`GET /api/reports/sales/daily?from=2026-09-26&to=2026-09-30` dành cho ADMIN. Khoảng ngày theo UTC, tính cả hai đầu và tối đa 366 ngày. API trả các ngày đã có đơn hoàn tất. Mỗi dòng có `completedOrders`, `unitsSold` và `completedOrderValue` tính bằng VND theo số lượng và đơn giá đã lưu lúc đặt. ByteMe ghi nhận giá trị đơn hoàn tất theo trạng thái đơn hàng.

**CQRS** dùng `sales_report_daily` làm mô hình đọc. Worker đăng ký `orders.status.completed` qua hàng đợi riêng `byteme.sales-report` trên exchange `byteme.order-events`. Worker lấy số lượng và đơn giá của một đơn đã commit, rồi ghi dấu theo mã đơn và cộng vào bảng theo ngày trong cùng một giao dịch. Phát lại đơn đã ghi nhận giữ nguyên tổng. Báo cáo có thể cập nhật trễ khi worker đang xử lý hàng đợi. Thông điệp vượt số lần thử nằm trong `byteme.sales-report.dead`.

Với MySQL đang có dữ liệu, áp dụng [V7](src/main/resources/db/migration/V7__sales_report.sql) để nạp báo cáo từ các đơn đã hoàn tất. Chạy V7 sau khi nạp `seed.sql` nếu muốn xem dữ liệu mẫu trong báo cáo. Dừng các backend đang ghi đơn và các worker báo cáo trong lúc chạy V7 để snapshot và tổng theo ngày đồng nhất. Các lệnh dưới đây áp dụng cho một backend Docker Compose.

```sh
docker compose stop backend
docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_PASSWORD" mysql -u "$MYSQL_USER" "$MYSQL_DATABASE"' < src/main/resources/db/migration/V7__sales_report.sql
docker compose up --build -d backend
```
