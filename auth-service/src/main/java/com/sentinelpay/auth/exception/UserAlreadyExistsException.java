package com.sentinelpay.auth.exception;

/**
 * Thrown when registration uses a username or email that already exists.
 * Maps to HTTP 409 Conflict.
 */
public class UserAlreadyExistsException extends RuntimeException {

    /**
     * Creates a UserAlreadyExistsException with a message.
     *
     * @param message the detail error message
     */
    public UserAlreadyExistsException(String message) {
        super(message);
    }
}
