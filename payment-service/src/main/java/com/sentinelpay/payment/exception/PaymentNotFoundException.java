package com.sentinelpay.payment.exception;

/**
 * Thrown when a requested payment record does not exist.
 */
public class PaymentNotFoundException extends RuntimeException {

    public PaymentNotFoundException(String message) {
        super(message);
    }
}
