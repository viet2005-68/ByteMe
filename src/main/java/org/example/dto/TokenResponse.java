package org.example.dto;

public record TokenResponse(String accessToken, String tokenType, long expiresIn,
                            String refreshToken, long refreshExpiresIn, AccountRecord user) {
    public static TokenResponse of(SessionTokens tokens) {
        return new TokenResponse(tokens.access().value(), "Bearer", tokens.access().expiresIn(),
                tokens.refresh().value(), tokens.refresh().expiresIn(), tokens.user());
    }
    @Override public String toString() { return "TokenResponse[REDACTED]"; }
}
