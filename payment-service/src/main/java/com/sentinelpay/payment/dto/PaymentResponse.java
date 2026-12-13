package com.sentinelpay.payment.dto;

import com.sentinelpay.payment.entity.Payment;
import com.sentinelpay.payment.enums.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Response payload for {@code POST /api/v1/payments} and {@code GET /api/v1/payments/{id}}.
 *
 * <p>Matches the contract in the assignment spec (section 3.7). Card data is exposed ONLY as
 * {@code maskedCard} ({@code **** **** **** 1234}). The {@code cardToken}, owner {@code userId},
 * and internal {@code version} are deliberately NOT exposed over the wire.
 *
 * @param failureReason null unless {@code status} is DECLINED or FAILED
 */
public record PaymentResponse(
        UUID paymentId,
        String merchantOrderId,
        PaymentStatus status,
        BigDecimal amount,
        String currency,
        String maskedCard,
        String failureReason,
        Instant createdAt,
        Instant updatedAt
) {

    /**
     * Maps a {@link Payment} entity to its API representation, so entities never leave the service layer.
     */
    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(
                payment.getPaymentId(),
                payment.getMerchantOrderId(),
                payment.getStatus(),
                payment.getAmount(),
                payment.getCurrency(),
                payment.getMaskedCard(),
                payment.getFailureReason(),
                payment.getCreatedAt(),
                payment.getUpdatedAt()
        );
    }
}
