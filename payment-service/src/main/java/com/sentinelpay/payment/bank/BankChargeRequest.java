package com.sentinelpay.payment.bank;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * What payment-service sends to the bank. {@code paymentId} doubles as the bank-side idempotency
 * reference: if a charge call is retried (by Resilience4j or after a network blip), the bank
 * recognises the same paymentId and does not charge twice.
 *
 * <p>Only the card token travels; the raw card number never exists in this system.
 */
public record BankChargeRequest(
        UUID paymentId,
        String merchantOrderId,
        BigDecimal amount,
        String currency,
        String cardToken
) {

    /** Card token is deliberately left out so it never ends up in a log line. */
    @Override
    public String toString() {
        return "BankChargeRequest[paymentId=" + paymentId + ", merchantOrderId=" + merchantOrderId
                + ", amount=" + amount + ", currency=" + currency + "]";
    }
}
