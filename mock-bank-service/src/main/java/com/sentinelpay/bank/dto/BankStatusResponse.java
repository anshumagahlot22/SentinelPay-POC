package com.sentinelpay.bank.dto;

import com.sentinelpay.bank.config.BankMode;

/**
 * Current behaviour and counters, for demos: {@code chargesApproved} shows how many payments the
 * bank actually charged, which is the number that must never exceed one per payment.
 *
 * @param mode              current mode
 * @param delayMs           delay used by SLOW mode
 * @param requestsReceived  every charge call, replays included
 * @param chargesApproved   distinct payments charged
 * @param chargesDeclined   distinct payments declined
 * @param replaysAnswered   calls answered from memory because the paymentId was already decided
 */
public record BankStatusResponse(
        BankMode mode,
        long delayMs,
        long requestsReceived,
        long chargesApproved,
        long chargesDeclined,
        long replaysAnswered
) {
}
