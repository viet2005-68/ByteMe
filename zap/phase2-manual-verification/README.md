# Kiểm tra thủ công SEC-01/02/05 sau khi sửa (không phải kết quả ZAP)

Ngày: 2026-12-03. Jar build từ nhánh `phase2/auth-resilience`, profile mặc định, chạy local trên cổng 8080.
Đợt quét ZAP lại (`zap/phase2-*`) **chưa chạy**; file này chỉ ghi các kiểm tra bằng `curl` và Chrome headless.

```text
## GET /swagger-ui/index.html
HTTP/1.1 200 
X-Content-Type-Options: nosniff
X-Frame-Options: DENY
Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; style-src-attr 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self'; manifest-src 'self'; form-action 'self'; base-uri 'self'; frame-ancestors 'none'
## DOMPurify trong bundle
DOMPurify.version="3.4.17"
## swagger-initializer / oauth2-redirect
200
HTTP/1.1 200 
Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; style-src-attr 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self'; manifest-src 'self'; form-action 'self'; base-uri 'self'; frame-ancestors 'none'
## inline <script> trong index.html (CSP chặn nếu có)
0
## GET /error
HTTP/1.1 404 
Cache-Control: no-store
X-Content-Type-Options: nosniff
X-Frame-Options: DENY
Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; style-src-attr 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self'; manifest-src 'self'; form-action 'self'; base-uri 'self'; frame-ancestors 'none'
Content-Type: application/json

{"status":404,"code":"NOT_FOUND","message":"Không tìm thấy tài nguyên.","path":"/error","fieldErrors":[]}

## GET /api/foods headers
HTTP/1.1 200 
Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; style-src-attr 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self'; manifest-src 'self'; form-action 'self'; base-uri 'self'; frame-ancestors 'none'
## POST /api/auth/token sai mật khẩu
HTTP/1.1 401 
Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; style-src-attr 'unsafe-inline'; img-src 'self' data:; font-src 'self'; connect-src 'self'; manifest-src 'self'; form-action 'self'; base-uri 'self'; frame-ancestors 'none'
{"status":401,"code":"INVALID_CREDENTIALS","message":"Email hoặc mật khẩu không chính xác.","path":"/api/auth/token","fieldErrors":[]}
```

## Swagger UI dưới CSP (Chrome headless, `--dump-dom`, sau commit thêm hash thẻ style)

- Số operation render ra: 18 (`opblock-summary-path`).
- Số vi phạm CSP trong console: 0.

Lưu ý: khối CSP ở trên lấy trước commit thêm hash `sha256-RL3ie0nH...` vào `style-src`; header hiện tại có thêm hash này.
