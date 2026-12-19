package com.sentinelpay.bank.config;

/**
 * How the mock bank behaves. Switched at startup with {@code mock-bank.mode} or at runtime with
 * {@code PUT /api/v1/bank/admin/behavior}.
 */
public enum BankMode {
    /** Approve every charge (unless the card token asks for a decline). */
    SUCCESS,
    /** Decline every charge. A decline is a normal 200 answer, never an error. */
    DECLINE,
    /** Wait {@code delay} before answering, then approve. Used to trip the 3s time limiter. */
    SLOW,
    /** Answer every charge with HTTP 503, as if the bank were down. Used to open the circuit breaker. */
    DOWN
}
