package org.example.dto;

public record RefreshRequest(String refreshToken) {
    @Override public String toString() { return "RefreshRequest[REDACTED]"; }
}
