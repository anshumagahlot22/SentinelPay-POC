package com.sentinelpay.bank.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * A charge request from payment-service. {@code paymentId} is the bank-side idempotency
 * reference: the same paymentId always gets the same answer and is charged at most once.
 */
public record ChargeRequest(
        @NotNull UUID paymentId,
        String merchantOrderId,
        @NotNull @DecimalMin(value = "0.01") BigDecimal amount,
        @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
        @NotBlank String cardToken
) {

    /** The card token stays out of logs. */
    @Override
    public String toString() {
        return "ChargeRequest[paymentId=" + paymentId + ", merchantOrderId=" + merchantOrderId
                + ", amount=" + amount + ", currency=" + currency + "]";
    }
}
