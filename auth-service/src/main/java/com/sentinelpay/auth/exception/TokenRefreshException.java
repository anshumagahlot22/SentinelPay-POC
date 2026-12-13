package com.sentinelpay.auth.exception;

/**
 * Thrown when a refresh token is invalid, expired, revoked, or reused.
 * Maps to HTTP 401 Unauthorized.
 */
public class TokenRefreshException extends RuntimeException {

    /**
     * Creates a TokenRefreshException with a message.
     *
     * @param message the detail error message
     */
    public TokenRefreshException(String message) {
        super(message);
    }
}
