package com.sentinelpay.payment.exception;

/**
 * Thrown when an Idempotency-Key is reused with a different request payload (HTTP 409 Conflict).
 */
public class IdempotencyConflictException extends RuntimeException {

    public IdempotencyConflictException(String message) {
        super(message);
    }
}
