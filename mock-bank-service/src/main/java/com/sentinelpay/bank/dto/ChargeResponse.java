package com.sentinelpay.bank.dto;

import java.util.UUID;

/**
 * The bank's answer. A decline is {@code approved=false} with a reason, sent as HTTP 200,
 * because a decline is a business answer, not a failure of the bank.
 */
public record ChargeResponse(UUID paymentId, boolean approved, String authorizationCode, String declineReason) {

    public static ChargeResponse approved(UUID paymentId, String authorizationCode) {
        return new ChargeResponse(paymentId, true, authorizationCode, null);
    }

    public static ChargeResponse declined(UUID paymentId, String reason) {
        return new ChargeResponse(paymentId, false, null, reason);
    }
}
