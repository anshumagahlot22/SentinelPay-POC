package com.sentinelpay.payment.enums;

/**
 * Payment lifecycle state machine.
 *
 * <pre>
 *   CREATED ──► AUTHORIZED ──► CAPTURED ──► REFUNDED
 *      │  │          │
 *      │  ▼          ▼
 *      │ DECLINED  FAILED
 *      ▼
 *    FAILED
 * </pre>
 *
 * <ul>
 *   <li>{@code CREATED → DECLINED}: the bank refuses the charge instead of authorizing it.
 *       DECLINED is final — a declined payment is never retried (hard constraint).</li>
 *   <li>{@code CREATED → FAILED}: the bank could not be reached (timeout, circuit open, 5xx).</li>
 *   <li>{@code AUTHORIZED → FAILED}: an infrastructure error after authorization, before capture.</li>
 *   <li>{@code CAPTURED → REFUNDED}: admin refund.</li>
 * </ul>
 *
 * Terminal states: DECLINED, FAILED, REFUNDED.
 */
public enum PaymentStatus {

    CREATED,
    AUTHORIZED,
    CAPTURED,
    DECLINED,
    FAILED,
    REFUNDED;

    public boolean canTransitionTo(PaymentStatus next) {
        return switch (this) {
            case CREATED -> next == AUTHORIZED || next == DECLINED || next == FAILED;
            case AUTHORIZED -> next == CAPTURED || next == FAILED;
            case CAPTURED -> next == REFUNDED;
            case DECLINED, FAILED, REFUNDED -> false;
        };
    }
}
