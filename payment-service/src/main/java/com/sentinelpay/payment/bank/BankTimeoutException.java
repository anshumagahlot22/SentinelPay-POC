package com.sentinelpay.payment.bank;

/**
 * The bank did not answer within the time limit (3s). Counted as a failure by the circuit
 * breaker, but not retried: the slow bank may still be working on the charge, and retrying a
 * dependency that is already slow only adds load and makes the client wait longer.
 */
public class BankTimeoutException extends BankUnavailableException {

    public BankTimeoutException(String message, Throwable cause) {
        super(message, cause);
    }
}
