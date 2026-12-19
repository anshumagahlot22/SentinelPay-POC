package com.sentinelpay.payment.service;

import com.sentinelpay.payment.dto.PaymentResponse;

/**
 * Outcome of {@code POST /payments}.
 *
 * @param created true when this request created the payment (HTTP 201); false when it is a replay
 *                of an earlier request with the same Idempotency-Key (HTTP 200, same paymentId)
 */
public record PaymentResult(PaymentResponse payment, boolean created) {
}
