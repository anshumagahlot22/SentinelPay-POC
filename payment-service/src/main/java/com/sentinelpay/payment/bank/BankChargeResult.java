package com.sentinelpay.payment.bank;

/**
 * The bank's answer when it was reachable. A decline is a normal answer, not an exception:
 * that keeps it out of the retry/circuit-breaker paths, because a decline must never be retried.
 *
 * @param approved          true if the bank authorized and captured the charge
 * @param authorizationCode bank reference for an approved charge, null otherwise
 * @param declineReason     human-readable reason for a decline, null otherwise
 */
public record BankChargeResult(boolean approved, String authorizationCode, String declineReason) {

    public static BankChargeResult approved(String authorizationCode) {
        return new BankChargeResult(true, authorizationCode, null);
    }

    public static BankChargeResult declined(String reason) {
        return new BankChargeResult(false, null, reason);
    }
}
