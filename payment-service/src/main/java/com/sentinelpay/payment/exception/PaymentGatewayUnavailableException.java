package com.sentinelpay.payment.exception;

import java.util.UUID;

/**
 * The bank could not be reached, so the payment was recorded as FAILED without charging the
 * customer (HTTP 503). Retrying the same Idempotency-Key returns this same answer; a new attempt
 * needs a new key.
 */
public class PaymentGatewayUnavailableException extends RuntimeException {

    private final UUID paymentId;

    public PaymentGatewayUnavailableException(UUID paymentId) {
        super("Payment gateway is unavailable; payment " + paymentId
                + " was not charged. Retry later with a new Idempotency-Key.");
        this.paymentId = paymentId;
    }

    public UUID getPaymentId() {
        return paymentId;
    }
}
