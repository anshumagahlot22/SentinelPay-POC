package com.sentinelpay.bank.service;

/** Thrown in DOWN mode; turned into HTTP 503 so payment-service sees a hard bank failure. */
public class BankDownException extends RuntimeException {

    public BankDownException() {
        super("Bank is unavailable (mock DOWN mode)");
    }
}
