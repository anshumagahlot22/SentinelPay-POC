package com.sentinelpay.payment.exception;

/**
 * Thrown when a non-admin user attempts to access or modify a payment owned by another user.
 */
public class UnauthorizedPaymentAccessException extends RuntimeException {

    public UnauthorizedPaymentAccessException(String message) {
        super(message);
    }
}
