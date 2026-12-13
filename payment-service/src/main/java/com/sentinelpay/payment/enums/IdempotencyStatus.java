package com.sentinelpay.payment.enums;

/**
 * Lifecycle of an {@code Idempotency-Key}.
 *
 * <ul>
 *   <li>{@code PENDING}: the key is claimed and the bank call is in flight. A concurrent request
 *       with the same key gets 409 {@code IDEMPOTENCY_REQUEST_IN_PROGRESS}.</li>
 *   <li>{@code COMPLETED}: the payment reached a final result (CAPTURED, DECLINED or FAILED).
 *       A retry with the same payload gets that stored result back, with no new charge.</li>
 *   <li>{@code FAILED}: processing crashed before completion. Set by the stale-key cleanup job,
 *       so the key does not stay PENDING forever.</li>
 * </ul>
 */
public enum IdempotencyStatus {
    PENDING,
    COMPLETED,
    FAILED
}
