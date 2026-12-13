package com.sentinelpay.auth.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * Request body for refreshing an expired access token.
 *
 * @param refreshToken the UUID refresh token string
 */
public record RefreshTokenRequest(
        @NotBlank(message = "Refresh token is required")
        String refreshToken
) {}
