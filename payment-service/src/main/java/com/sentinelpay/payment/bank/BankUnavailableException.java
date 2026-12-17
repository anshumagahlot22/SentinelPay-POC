package com.sentinelpay.payment.bank;

/**
 * The bank gave no usable answer: timeout, connection refused or a 5xx. This is the only
 * exception treated as transient (retryable / counted by the circuit breaker).
 */
public class BankUnavailableException extends RuntimeException {

    public BankUnavailableException(String message) {
        super(message);
    }

    public BankUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
