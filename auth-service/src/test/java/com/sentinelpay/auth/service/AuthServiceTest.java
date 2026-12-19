package com.sentinelpay.auth.service;

import com.sentinelpay.auth.dto.LoginRequest;
import com.sentinelpay.auth.dto.TokenResponse;
import com.sentinelpay.auth.entity.UserEntity;
import com.sentinelpay.auth.exception.InvalidCredentialsException;
import com.sentinelpay.auth.repository.RefreshTokenRepository;
import com.sentinelpay.auth.repository.RoleRepository;
import com.sentinelpay.auth.repository.UserRepository;
import com.sentinelpay.auth.security.JwtTokenProvider;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuthServiceTest {

    private static final long ACCESS_MS = 900_000;          // 15 minutes
    private static final long REFRESH_MS = 604_800_000;     // 7 days

    private final UserRepository users = mock(UserRepository.class);
    private final RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final JwtTokenProvider jwt = new JwtTokenProvider(
            "unit-test-secret-key-that-is-at-least-256-bits-long", ACCESS_MS, REFRESH_MS);
    private final AuthService service = new AuthService(users, mock(RoleRepository.class), refreshTokens, jwt, encoder);

    @Test
    void login_expiresInIsTheAccessTokenLifetime_notTheRefreshTokens() {
        UserEntity user = new UserEntity("user", "user@example.com", "hash");
        ReflectionTestUtils.setField(user, "id", UUID.randomUUID());   // set by JPA in real life
        when(users.findByUsername("user")).thenReturn(Optional.of(user));
        when(encoder.matches("User@123456", "hash")).thenReturn(true);

        TokenResponse tokens = service.login(new LoginRequest("user", "User@123456"));

        assertThat(tokens.expiresIn()).isEqualTo(900);       // seconds, matches the JWT's exp
        assertThat(tokens.tokenType()).isEqualTo("Bearer");
        assertThat(tokens.refreshToken()).isNotBlank();
        verify(refreshTokens).save(any());                   // stored (as a hash)
    }

    @Test
    void login_wrongPassword_isRejected_andNoTokenIsStored() {
        UserEntity user = new UserEntity("user", "user@example.com", "hash");
        when(users.findByUsername("user")).thenReturn(Optional.of(user));
        when(encoder.matches("nope", "hash")).thenReturn(false);

        assertThatThrownBy(() -> service.login(new LoginRequest("user", "nope")))
                .isInstanceOf(InvalidCredentialsException.class);
        verify(refreshTokens, never()).save(any());
    }
}
