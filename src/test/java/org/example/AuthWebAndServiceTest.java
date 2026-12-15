package org.example;

import java.util.Optional;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.example.controller.AuthController;
import org.example.dto.*;
import org.example.entity.AccountStatus;
import org.example.repository.AccountRepository;
import org.example.service.*;
import org.example.config.SecurityConfiguration;
import org.example.platform.security.HashingBulkhead;
import org.example.platform.security.LoginRateLimiter;
import org.example.shared.api.Role;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AuthController.class)
@ActiveProfiles("test")
@Import(SecurityConfiguration.class)
class AuthWebAndServiceTest {

    @Autowired MockMvc http;
    @Autowired ObjectMapper mapper;
    @MockitoBean RegisterService registerService;
    @MockitoBean LoginService loginService;
    @MockitoBean LoginRateLimiter limiter;
    @MockitoBean RefreshTokenService sessions;
    @MockitoBean JwtDecoder decoder;

    AccountRepository repository;
    PasswordHasher passwords;
    TokenIssuer tokens;
    LoginService realLoginService;
    RegisterService realRegisterService;

    @BeforeEach
    void setUp() {
        repository = mock(AccountRepository.class);
        passwords = mock(PasswordHasher.class);
        tokens = mock(TokenIssuer.class);
        when(passwords.hash(anyString())).thenReturn("hashed-pass");
        when(passwords.matches(eq("Secret123!"), eq("hashed-pass"))).thenReturn(true);
        when(passwords.matches(eq("WrongPass"), eq("hashed-pass"))).thenReturn(false);

        realLoginService = new LoginService(repository, passwords, tokens);
        realRegisterService = new RegisterService(repository, passwords);
    }

    @Test
    void registerServiceSuccess() {
        when(repository.existsByEmailOrPhone("user@example.com", "0900000001")).thenReturn(false);
        var expected = new AccountRecord("1", "Nguyen Van A", "user@example.com", "0900000001", Role.CUSTOMER, AccountStatus.ACTIVE);
        when(repository.createCustomer(any())).thenReturn(expected);

        var result = realRegisterService.register(new RegisterCommand("Nguyen Van A", "user@example.com", "0900000001", "Secret123!", "Secret123!"));
        assertEquals("1", result.id());
        assertEquals("user@example.com", result.email());
        assertEquals(Role.CUSTOMER, result.role());
    }

    @Test
    void registerServicePasswordMismatch() {
        var ex = assertThrows(AuthFailure.class, () ->
            realRegisterService.register(new RegisterCommand("Nguyen Van A", "user@example.com", "0900000001", "Secret123!", "Mismatch!"))
        );
        assertEquals("PASSWORD_MISMATCH", ex.code());
    }

    @Test
    void registerServiceDuplicateAccount() {
        when(repository.existsByEmailOrPhone("dup@example.com", "0900000002")).thenReturn(true);
        assertThrows(DuplicateAccountException.class, () ->
            realRegisterService.register(new RegisterCommand("Nguyen Van A", "dup@example.com", "0900000002", "Secret123!", "Secret123!"))
        );
    }

    @Test
    void loginServiceSuccess() {
        var user = new AccountRecord("10", "User Ten", "ten@example.com", "0900000010", Role.CUSTOMER, AccountStatus.ACTIVE);
        when(repository.findCredentialByEmail("ten@example.com"))
                .thenReturn(Optional.of(new AccountCredential(user, "hashed-pass")));
        when(tokens.issue(any())).thenReturn(new AccessToken("mock-token", 5400, java.time.Instant.now().plusSeconds(5400)));

        var result = realLoginService.login(new LoginCommand("ten@example.com", "Secret123!"));
        assertEquals("mock-token", result.token().value());
        assertEquals("User Ten", result.user().fullName());
    }

    @Test
    void loginServiceInvalidCredentials() {
        var user = new AccountRecord("10", "User Ten", "ten@example.com", "0900000010", Role.CUSTOMER, AccountStatus.ACTIVE);
        when(repository.findCredentialByEmail("ten@example.com"))
                .thenReturn(Optional.of(new AccountCredential(user, "hashed-pass")));

        var ex = assertThrows(AuthFailure.class, () ->
            realLoginService.login(new LoginCommand("ten@example.com", "WrongPass"))
        );
        assertEquals("INVALID_CREDENTIALS", ex.code());
    }

    @Test
    void loginServiceAccountLocked() {
        var user = new AccountRecord("10", "User Ten", "ten@example.com", "0900000010", Role.CUSTOMER, AccountStatus.LOCKED);
        when(repository.findCredentialByEmail("ten@example.com"))
                .thenReturn(Optional.of(new AccountCredential(user, "hashed-pass")));

        var ex = assertThrows(AuthFailure.class, () ->
            realLoginService.login(new LoginCommand("ten@example.com", "Secret123!"))
        );
        assertEquals("ACCOUNT_NOT_ACTIVE", ex.code());
    }

    @Test
    void webRegisterEndpoint() throws Exception {
        var user = new AccountRecord("1", "Nguyen Van A", "a@example.com", "0900000001", Role.CUSTOMER, AccountStatus.ACTIVE);
        when(registerService.register(any())).thenReturn(user);

        http.perform(post("/api/auth/register")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                            "fullName": "Nguyen Van A",
                            "email": "a@example.com",
                            "phone": "0900000001",
                            "password": "Password123!",
                            "confirmPassword": "Password123!"
                        }
                        """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value("1"))
                .andExpect(jsonPath("$.email").value("a@example.com"))
                .andExpect(jsonPath("$.role").value("CUSTOMER"));
    }

    @Test
    void webLoginEndpoint() throws Exception {
        var user = new AccountRecord("1", "Nguyen Van A", "a@example.com", "0900000001", Role.CUSTOMER, AccountStatus.ACTIVE);
        var token = new AccessToken("jwt-token-abc", 5400, java.time.Instant.now().plusSeconds(5400));
        var login = new LoginResult(token, user);
        when(loginService.login(any())).thenReturn(login);
        var refresh = new RefreshToken("r".repeat(43), 1209600, java.time.Instant.now().plusSeconds(1209600));
        when(sessions.start(login)).thenReturn(new SessionTokens(token, refresh, user));

        http.perform(post("/api/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {
                            "email": "a@example.com",
                            "password": "Password123!"
                        }
                        """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("jwt-token-abc"))
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(5400))
                .andExpect(jsonPath("$.refreshToken").value("r".repeat(43)))
                .andExpect(jsonPath("$.refreshExpiresIn").value(1209600))
                .andExpect(jsonPath("$.user.id").value("1"));
        verify(limiter).attempt("a@example.com", "127.0.0.1");
        verify(limiter).succeeded("a@example.com", "127.0.0.1");
        verify(limiter, never()).failed(anyString());
    }

    @Test
    void onlyWrongPasswordsCountAsLoginFailures() throws Exception {
        when(loginService.login(any()))
                .thenThrow(new AuthFailure("INVALID_CREDENTIALS", "Email hoặc mật khẩu không chính xác."))
                .thenThrow(new AuthFailure("ACCOUNT_NOT_ACTIVE", "Tài khoản không hoạt động."));
        String body = """
                {"email": "a@example.com", "password": "Password123!"}
                """;

        http.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        verify(limiter).failed("a@example.com");

        http.perform(post("/api/auth/token").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        verify(limiter, times(1)).failed(anyString());
        verify(limiter, never()).succeeded(anyString(), anyString());
    }

    @Test
    void lockedOutLoginReturns429WithoutCheckingThePassword() throws Exception {
        doThrow(new LoginRateLimiter.LimitExceeded(120)).when(limiter).attempt(anyString(), anyString());

        http.perform(post("/api/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "a@example.com", "password": "Password123!"}
                        """))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "120"))
                .andExpect(jsonPath("$.code").value("LOGIN_RATE_LIMITED"));
        verifyNoInteractions(loginService);
    }

    @Test
    void loginBulkheadFullReturns503WithRetryAfter() throws Exception {
        when(loginService.login(any())).thenThrow(new HashingBulkhead.Rejected(1));

        http.perform(post("/api/auth/token")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                        {"email": "a@example.com", "password": "Password123!"}
                        """))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.status").value(503))
                .andExpect(jsonPath("$.code").value("LOGIN_BUSY"));
    }

    @Test
    void refreshEndpointRotatesWithoutPasswordAndMapsInvalidTokenTo401() throws Exception {
        var user = new AccountRecord("1", "Nguyen Van A", "a@example.com", "0900000001", Role.CUSTOMER, AccountStatus.ACTIVE);
        var token = new AccessToken("jwt-new", 5400, java.time.Instant.now().plusSeconds(5400));
        var refresh = new RefreshToken("n".repeat(43), 1209600, java.time.Instant.now().plusSeconds(1209600));
        when(sessions.refresh("o".repeat(43))).thenReturn(new SessionTokens(token, refresh, user));
        when(sessions.refresh("x".repeat(43)))
                .thenThrow(new AuthFailure("INVALID_REFRESH_TOKEN", "Refresh token không hợp lệ hoặc đã hết hạn."));

        http.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + "o".repeat(43) + "\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.accessToken").value("jwt-new"))
                .andExpect(jsonPath("$.refreshToken").value("n".repeat(43)));
        http.perform(post("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + "x".repeat(43) + "\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_REFRESH_TOKEN"));
        verifyNoInteractions(loginService);
        verify(limiter, never()).attempt(anyString(), anyString());
    }

    @Test
    void logoutReturns204() throws Exception {
        http.perform(post("/api/auth/logout").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"refreshToken\":\"" + "o".repeat(43) + "\"}"))
                .andExpect(status().isNoContent());
        verify(sessions).revoke("o".repeat(43));
    }
}
