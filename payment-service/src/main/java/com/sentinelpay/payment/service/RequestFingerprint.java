package com.sentinelpay.payment.service;

import com.sentinelpay.common.util.TokenHashUtil;
import com.sentinelpay.payment.dto.PaymentRequest;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/**
 * Builds the SHA-256 fingerprint stored with an Idempotency-Key, used to tell
 * "same key, same request" (replay) from "same key, different request" (409).
 *
 * <p>The fingerprint is computed from a canonical string, not from raw JSON, so that harmless
 * differences (field order, whitespace, {@code 10.0} vs {@code 10.00}) don't count as a
 * different request. The caller's userId is part of it: a key reused by another user is a
 * conflict, and can never return someone else's payment.
 */
public final class RequestFingerprint {

    private RequestFingerprint() {
    }

    public static String of(UUID userId, PaymentRequest request) {
        PaymentRequest.PaymentMethod method = request.paymentMethod();
        String canonical = String.join("|",
                "v1",
                userId.toString(),
                request.merchantOrderId(),
                normalize(request.amount()),
                request.currency(),
                method.type(),
                method.cardToken(),
                method.last4(),
                method.brand(),
                Objects.toString(request.description(), ""));
        return TokenHashUtil.sha256(canonical);
    }

    private static String normalize(BigDecimal amount) {
        return amount.stripTrailingZeros().toPlainString();
    }
}
