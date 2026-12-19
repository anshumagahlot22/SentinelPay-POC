package com.sentinelpay.auth.service;

import com.sentinelpay.auth.dto.LoginRequest;
import com.sentinelpay.auth.dto.RefreshTokenRequest;
import com.sentinelpay.auth.dto.RegisterRequest;
import com.sentinelpay.auth.dto.RegisterResponse;
import com.sentinelpay.auth.dto.TokenResponse;
import com.sentinelpay.auth.entity.RefreshTokenEntity;
import com.sentinelpay.auth.entity.RoleEntity;
import com.sentinelpay.auth.entity.UserEntity;
import com.sentinelpay.auth.exception.InvalidCredentialsException;
import com.sentinelpay.auth.exception.TokenRefreshException;
import com.sentinelpay.auth.exception.UserAlreadyExistsException;
import com.sentinelpay.auth.repository.RefreshTokenRepository;
import com.sentinelpay.auth.repository.RoleRepository;
import com.sentinelpay.auth.repository.UserRepository;
import com.sentinelpay.auth.security.JwtTokenProvider;
import com.sentinelpay.common.util.TokenHashUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Authentication service handling registration, login, and refresh token rotation with reuse detection.
 */
@Service
@Transactional(readOnly = true)
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final JwtTokenProvider jwtTokenProvider;
    private final PasswordEncoder passwordEncoder;

    public AuthService(UserRepository userRepository,
                       RoleRepository roleRepository,
                       RefreshTokenRepository refreshTokenRepository,
                       JwtTokenProvider jwtTokenProvider,
                       PasswordEncoder passwordEncoder) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.jwtTokenProvider = jwtTokenProvider;
        this.passwordEncoder = passwordEncoder;
    }

    /**
     * Registers a new user with default ROLE_USER role and BCrypt-hashed password.
     *
     * @param request the registration request
     * @return confirmation of the created account
     * @throws UserAlreadyExistsException if username or email is already taken
     */
    @Transactional
    public RegisterResponse register(RegisterRequest request) {
        if (userRepository.existsByUsername(request.username())) {
            throw new UserAlreadyExistsException(
                    "Username '" + request.username() + "' is already taken");
        }
        if (userRepository.existsByEmail(request.email())) {
            throw new UserAlreadyExistsException(
                    "Email '" + request.email() + "' is already registered");
        }

        String passwordHash = passwordEncoder.encode(request.password());
        UserEntity user = new UserEntity(request.username(), request.email(), passwordHash);

        RoleEntity userRole = roleRepository.findByName("ROLE_USER")
                .orElseThrow(() -> new IllegalStateException(
                        "ROLE_USER not found in database — check Flyway migration V2"));
        user.addRole(userRole);

        UserEntity savedUser = userRepository.save(user);
        log.info("User registered: username='{}', id={}", savedUser.getUsername(), savedUser.getId());

        return new RegisterResponse(
                savedUser.getId(),
                savedUser.getUsername(),
                savedUser.getEmail(),
                savedUser.getRoleNames()
        );
    }

    /**
     * Authenticates user credentials and issues an access and refresh token pair.
     *
     * @param request the login request
     * @return token pair (access token + refresh token)
     * @throws InvalidCredentialsException if username or password is incorrect, or account is disabled
     */
    @Transactional
    public TokenResponse login(LoginRequest request) {
        UserEntity user = userRepository.findByUsername(request.username())
                .orElseThrow(() -> new InvalidCredentialsException("Invalid username or password"));

        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new InvalidCredentialsException("Invalid username or password");
        }

        if (!user.isEnabled()) {
            throw new InvalidCredentialsException("Account is disabled");
        }

        return issueTokenPair(user);
    }

    /**
     * Refreshes an expired access token using a valid refresh token (with reuse detection).
     *
     * @param request the refresh request containing the refresh token
     * @return new token pair
     * @throws TokenRefreshException if token is missing, expired, or was already used (reuse detection)
     */
    @Transactional
    public TokenResponse refreshToken(RefreshTokenRequest request) {
        String tokenHash = TokenHashUtil.sha256(request.refreshToken());

        RefreshTokenEntity storedToken = refreshTokenRepository.findByTokenHash(tokenHash)
                .orElseThrow(() -> new TokenRefreshException("Refresh token not found"));

        // If a revoked token is used again, revoke all tokens for this user for security
        if (storedToken.isRevoked()) {
            log.warn("Refresh token reuse detected for user id={}. Revoking all sessions.",
                    storedToken.getUser().getId());
            refreshTokenRepository.revokeAllByUserId(storedToken.getUser().getId());
            throw new TokenRefreshException(
                    "Refresh token reuse detected — all sessions have been revoked. Please log in again.");
        }

        if (storedToken.isExpired()) {
            throw new TokenRefreshException("Refresh token has expired. Please log in again.");
        }

        // Revoke the old refresh token (single-use)
        storedToken.revoke();
        refreshTokenRepository.save(storedToken);

        UserEntity user = storedToken.getUser();
        log.info("Token refreshed for user '{}'", user.getUsername());

        return issueTokenPair(user);
    }

    /**
     * Issues a new JWT access token and saves the hashed refresh token in the database.
     *
     * @param user the authenticated user entity
     * @return new TokenResponse with access and refresh tokens
     */
    private TokenResponse issueTokenPair(UserEntity user) {
        String accessToken = jwtTokenProvider.generateAccessToken(user);
        String rawRefreshToken = jwtTokenProvider.generateRefreshToken();
        String refreshTokenHash = TokenHashUtil.sha256(rawRefreshToken);

        Instant expiresAt = Instant.now().plusMillis(jwtTokenProvider.getRefreshTokenExpirationMs());

        RefreshTokenEntity refreshTokenEntity = new RefreshTokenEntity(user, refreshTokenHash, expiresAt);
        refreshTokenRepository.save(refreshTokenEntity);

        // expiresIn describes the access token (what the client sends on every call), not the
        // refresh token: a client uses it to know when to refresh.
        return TokenResponse.bearer(
                accessToken,
                rawRefreshToken,
                jwtTokenProvider.getAccessTokenExpirationMs()
        );
    }
}
