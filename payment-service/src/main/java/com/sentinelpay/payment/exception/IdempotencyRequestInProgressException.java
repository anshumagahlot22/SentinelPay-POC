package com.sentinelpay.payment.exception;

/**
 * A request with the same Idempotency-Key is still being processed (HTTP 409). The client should
 * retry the same request a little later and will then get the stored result.
 */
public class IdempotencyRequestInProgressException extends RuntimeException {

    public IdempotencyRequestInProgressException(String message) {
        super(message);
    }
}
