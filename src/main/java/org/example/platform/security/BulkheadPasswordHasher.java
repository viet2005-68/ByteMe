package org.example.platform.security;

import org.example.service.PasswordHasher;

/** Bọc một PasswordHasher để mọi phép băm (login và đăng ký) đi qua cùng một bulkhead. */
public final class BulkheadPasswordHasher implements PasswordHasher {
    private final PasswordHasher delegate;
    private final HashingBulkhead bulkhead;

    public BulkheadPasswordHasher(PasswordHasher delegate, HashingBulkhead bulkhead) {
        this.delegate = delegate;
        this.bulkhead = bulkhead;
    }

    @Override public String hash(String rawPassword) {
        return bulkhead.call(() -> delegate.hash(rawPassword));
    }

    @Override public boolean matches(String rawPassword, String storedHash) {
        return bulkhead.call(() -> delegate.matches(rawPassword, storedHash));
    }
}
