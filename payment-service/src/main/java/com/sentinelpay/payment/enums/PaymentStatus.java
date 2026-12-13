package com.sentinelpay.payment.enums;

/**
 * Payment lifecycle state machine.
 *
 * Transitions (per POC requirement / CLAUDE.md):
 *   CREATED -> AUTHORIZED -> CAPTURED -> REFUNDED
 *                   |
 *                   +-> DECLINED
 *                   |
 *                   +-> FAILED
 *
 * Terminal states: DECLINED, FAILED, REFUNDED.
 * DECLINED is final — never retry a declined payment (hard constraint).
 * FAILED is internal-error terminal for the POC flow (retry deferred).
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
            case CREATED -> next == PaymentStatus.AUTHORIZED || next == PaymentStatus.FAILED;
            case AUTHORIZED -> next == PaymentStatus.CAPTURED || next == PaymentStatus.DECLINED;
            case CAPTURED -> next == PaymentStatus.REFUNDED;
            case DECLINED, FAILED, REFUNDED -> false;
        };
    }
}
