package com.sentinelpay.auth.exception;

/**
 * Thrown when login fails due to incorrect username or password.
 * Maps to HTTP 401 Unauthorized.
 */
public class InvalidCredentialsException extends RuntimeException {

    /**
     * Creates an InvalidCredentialsException with a message.
     *
     * @param message the detail error message
     */
    public InvalidCredentialsException(String message) {
        super(message);
    }
}
