package com.sentinelpay.payment.dto;

import com.sentinelpay.payment.entity.Payment;
import com.sentinelpay.payment.entity.Refund;
import com.sentinelpay.payment.enums.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Response payload for {@code POST /api/v1/payments/{id}/refunds} (ADMIN only).
 *
 * @param paymentStatus  payment status after this refund (PARTIALLY_REFUNDED or REFUNDED)
 * @param totalRefunded  everything refunded on this payment so far, this refund included
 */
public record RefundResponse(
        UUID refundId,
        UUID paymentId,
        BigDecimal amount,
        String currency,
        String reason,
        PaymentStatus paymentStatus,
        BigDecimal totalRefunded,
        Instant createdAt
) {

    public static RefundResponse from(Refund refund, Payment payment) {
        return new RefundResponse(
                refund.getRefundId(),
                refund.getPaymentId(),
                refund.getAmount(),
                refund.getCurrency(),
                refund.getReason(),
                payment.getStatus(),
                payment.getRefundedAmount(),
                refund.getCreatedAt());
    }
}
