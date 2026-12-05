package org.example.controller;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.boot.web.servlet.error.ErrorController;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.example.common.ApiError;

/**
 * SEC-05: thay BasicErrorController. Lỗi lọt ra ngoài Spring MVC (filter, container) và request gọi
 * thẳng {@code /error} đều nhận cùng dạng {@link ApiError} như các endpoint khác, với HTTP status thật.
 * Pha 1 trả {@code status: 999, error: "None"} kèm HTTP 500 khi gọi thẳng {@code GET /error}.
 */
@RestController
public class ApiErrorController implements ErrorController {
    @RequestMapping(path = "/error", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiError> error(HttpServletRequest request) {
        // Không có thuộc tính lỗi nghĩa là client gọi thẳng /error: không có tài nguyên nào ở đây.
        HttpStatus status = request.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) instanceof Integer code
                ? HttpStatus.resolve(code) : HttpStatus.NOT_FOUND;
        if (status == null || !status.isError()) status = HttpStatus.INTERNAL_SERVER_ERROR;
        String path = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI) instanceof String uri
                ? uri : request.getRequestURI();
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(new ApiError(status.value(), code(status), message(status), path));
    }

    private static String code(HttpStatus status) {
        return switch (status) {
            case UNAUTHORIZED -> "UNAUTHENTICATED";
            case FORBIDDEN -> "FORBIDDEN";
            case NOT_FOUND -> "NOT_FOUND";
            case METHOD_NOT_ALLOWED -> "METHOD_NOT_ALLOWED";
            case PAYLOAD_TOO_LARGE -> "PAYLOAD_TOO_LARGE";
            case UNSUPPORTED_MEDIA_TYPE -> "UNSUPPORTED_MEDIA_TYPE";
            case TOO_MANY_REQUESTS -> "TOO_MANY_REQUESTS";
            case SERVICE_UNAVAILABLE -> "SERVICE_UNAVAILABLE";
            default -> status.is4xxClientError() ? "BAD_REQUEST" : "INTERNAL_ERROR";
        };
    }

    private static String message(HttpStatus status) {
        return switch (status) {
            case UNAUTHORIZED -> "Cần token hợp lệ.";
            case FORBIDDEN -> "Không có quyền truy cập.";
            case NOT_FOUND -> "Không tìm thấy tài nguyên.";
            case METHOD_NOT_ALLOWED -> "Method không được hỗ trợ.";
            case SERVICE_UNAVAILABLE -> "Hệ thống đang quá tải, vui lòng thử lại sau.";
            default -> status.is4xxClientError() ? "Yêu cầu không hợp lệ." : "Đã xảy ra lỗi hệ thống.";
        };
    }
}
