package com.sentinelpay.auth.controller;

import com.sentinelpay.auth.dto.LoginRequest;
import com.sentinelpay.auth.dto.RefreshTokenRequest;
import com.sentinelpay.auth.dto.RegisterRequest;
import com.sentinelpay.auth.dto.RegisterResponse;
import com.sentinelpay.auth.dto.TokenResponse;
import com.sentinelpay.auth.service.AuthService;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST controller exposing public authentication endpoints for registration, login, and token refresh.
 */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private static final Logger log = LoggerFactory.getLogger(AuthController.class);

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    /**
     * Registers a new user.
     *
     * @param request validated registration details
     * @return 201 Created with user info
     */
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    public RegisterResponse register(@Valid @RequestBody RegisterRequest request) {
        log.info("Received registration request for username='{}', email='{}'",
                request.username(), request.email());
        return authService.register(request);
    }

    /**
     * Authenticates user credentials and returns tokens.
     *
     * @param request validated login credentials
     * @return 200 OK with access and refresh tokens
     */
    @PostMapping("/login")
    @ResponseStatus(HttpStatus.OK)
    public TokenResponse login(@Valid @RequestBody LoginRequest request) {
        log.info("Received login request for username='{}'", request.username());
        return authService.login(request);
    }

    /**
     * Exchanges an existing refresh token for a new token pair.
     *
     * @param request validated refresh token request
     * @return 200 OK with new access and refresh tokens
     */
    @PostMapping("/refresh")
    @ResponseStatus(HttpStatus.OK)
    public TokenResponse refresh(@Valid @RequestBody RefreshTokenRequest request) {
        log.info("Received refresh token request");
        return authService.refreshToken(request);
    }
}
