package com.sentinelpay.payment.exception;

/**
 * Thrown when a payment status transition is attempted that is not allowed
 * per the PaymentStateMachine rules (hard constraint in CLAUDE.md).
 */
public class InvalidStateTransitionException extends RuntimeException {

    public InvalidStateTransitionException(String message) {
        super(message);
    }
}