package com.sentinelpay.payment.enums;

/**
 * Payment lifecycle state machine.
 *
 * <pre>
 *   CREATED ──► AUTHORIZED ──► CAPTURED ──► PARTIALLY_REFUNDED ──► REFUNDED
 *      │  │          │             │          (repeatable)            ▲
 *      │  ▼          ▼             └──────────────────────────────────┘
 *      │ DECLINED  FAILED                    (full refund at once)
 *      ▼
 *    FAILED
 * </pre>
 *
 * <ul>
 *   <li>{@code CREATED → DECLINED}: the bank refuses the charge instead of authorizing it.
 *       DECLINED is final — a declined payment is never retried (hard constraint).</li>
 *   <li>{@code CREATED → FAILED}: the bank could not be reached (timeout, circuit open, 5xx).</li>
 *   <li>{@code AUTHORIZED → FAILED}: an infrastructure error after authorization, before capture.</li>
 *   <li>{@code CAPTURED → PARTIALLY_REFUNDED}: admin refunds part of the amount; more partial
 *       refunds keep it in PARTIALLY_REFUNDED until the full amount is given back.</li>
 *   <li>{@code CAPTURED / PARTIALLY_REFUNDED → REFUNDED}: the refunded total reaches the amount.</li>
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
    PARTIALLY_REFUNDED,
    REFUNDED;

    /** True for states that hold captured money that can still be refunded. */
    public boolean isRefundable() {
        return this == CAPTURED || this == PARTIALLY_REFUNDED;
    }

    public boolean canTransitionTo(PaymentStatus next) {
        return switch (this) {
            case CREATED -> next == AUTHORIZED || next == DECLINED || next == FAILED;
            case AUTHORIZED -> next == CAPTURED || next == FAILED;
            case CAPTURED, PARTIALLY_REFUNDED -> next == PARTIALLY_REFUNDED || next == REFUNDED;
            case DECLINED, FAILED, REFUNDED -> false;
        };
    }
}
