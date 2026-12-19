package com.sentinelpay.payment.exception;

/**
 * Thrown when a refund would give back more than was captured (HTTP 422).
 */
public class RefundAmountExceededException extends RuntimeException {

    public RefundAmountExceededException(String message) {
        super(message);
    }
}
