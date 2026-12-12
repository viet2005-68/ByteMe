package org.example.common;

/** Hệ thống đang quá tải ở một tài nguyên có giới hạn (hàng đợi đầy, chờ quá lâu): trả 503 + Retry-After. */
public class ServiceBusyException extends RuntimeException {
    private final String code;

    public ServiceBusyException(String code, String message) {
        super(message, null, false, false);
        this.code = code;
    }

    public String code() { return code; }
}
