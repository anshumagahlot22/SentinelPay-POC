package com.sentinelpay.ledger.service;

/**
 * A message that can never be processed, however often it is retried: unreadable JSON, a
 * missing field, a non-positive amount. The Kafka error handler sends it straight to the
 * dead-letter topic instead of retrying it.
 */
public class InvalidPaymentEventException extends RuntimeException {

    public InvalidPaymentEventException(String message) {
        super(message);
    }

    public InvalidPaymentEventException(String message, Throwable cause) {
        super(message, cause);
    }
}
