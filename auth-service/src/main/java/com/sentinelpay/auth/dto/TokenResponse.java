package com.sentinelpay.auth.dto;

/**
 * Response returned after successful login or token refresh.
 *
 * @param accessToken signed JWT access token for API requests
 * @param refreshToken opaque token used to obtain a new token pair
 * @param expiresIn access token lifetime in seconds
 * @param tokenType token type (always "Bearer")
 */
public record TokenResponse(
        String accessToken,
        String refreshToken,
        long expiresIn,
        String tokenType
) {
    /**
     * Helper factory method that automatically sets tokenType to "Bearer".
     *
     * @param accessToken the signed JWT access token
     * @param refreshToken the random refresh token
     * @param expiresInMs expiration time in milliseconds
     * @return TokenResponse instance
     */
    public static TokenResponse bearer(String accessToken, String refreshToken, long expiresInMs) {
        return new TokenResponse(accessToken, refreshToken, expiresInMs / 1000, "Bearer");
    }
}
