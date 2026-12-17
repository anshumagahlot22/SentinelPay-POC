package com.sentinelpay.payment.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Request payload for {@code POST /api/v1/payments}.
 *
 * <p>Must be accompanied by:
 * <ul>
 *   <li>{@code Idempotency-Key} header (UUID) — required for exactly-once processing</li>
 *   <li>{@code Authorization: Bearer <jwt>} — validated at gateway and locally (defense in depth)</li>
 * </ul>
 *
 * <p>The {@link PaymentMethod#cardToken()} is a tokenized reference; raw PAN is never accepted.
 */
public record PaymentRequest(
        @NotBlank(message = "merchantOrderId is required")
        @Size(max = 64, message = "merchantOrderId must be at most 64 characters")
        String merchantOrderId,

        @NotNull(message = "amount is required")
        @DecimalMin(value = "0.01", message = "amount must be greater than zero")
        @Digits(integer = 15, fraction = 4, message = "amount has too many digits")
        BigDecimal amount,

        @NotBlank(message = "currency is required")
        @Pattern(regexp = "USD|EUR|GBP|INR", message = "currency must be one of USD, EUR, GBP, INR")
        String currency,

        @NotNull(message = "paymentMethod is required")
        @Valid
        PaymentMethod paymentMethod,

        @Size(max = 255, message = "description must be at most 255 characters")
        String description
) {

    /**
     * Nested payment method details. Only {@code CARD} is supported in this POC.
     *
     * @param type      payment type, must be {@code "CARD"}
     * @param cardToken tokenized card reference (never raw PAN)
     * @param last4     last 4 digits, display only (masked as {@code **** **** **** 1234})
     * @param brand     card brand, e.g. {@code VISA}, {@code MASTERCARD}
     */
    public record PaymentMethod(
            @NotBlank(message = "paymentMethod.type is required")
            @Pattern(regexp = "CARD", message = "paymentMethod.type must be CARD")
            String type,

            @NotBlank(message = "paymentMethod.cardToken is required")
            @Size(max = 64, message = "paymentMethod.cardToken must be at most 64 characters")
            String cardToken,

            @NotBlank(message = "paymentMethod.last4 is required")
            @Pattern(regexp = "\\d{4}", message = "paymentMethod.last4 must be exactly 4 digits")
            String last4,

            @NotBlank(message = "paymentMethod.brand is required")
            @Size(max = 20, message = "paymentMethod.brand must be at most 20 characters")
            String brand
    ) {

        /** Card token is left out so a logged request can never leak it. */
        @Override
        public String toString() {
            return "PaymentMethod[type=" + type + ", last4=" + last4 + ", brand=" + brand + "]";
        }
    }
}
