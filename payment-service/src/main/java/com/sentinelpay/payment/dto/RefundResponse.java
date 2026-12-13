package com.sentinelpay.payment.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Response payload for {@code POST /api/v1/payments/{id}/refunds} (ADMIN only).
 */
public record RefundResponse(
        UUID paymentId,
        UUID userId,
        BigDecimal amount,
        String currency,
        String status,
        String correlationId,
        Instant createdAt,
        Instant updatedAt
) {
}