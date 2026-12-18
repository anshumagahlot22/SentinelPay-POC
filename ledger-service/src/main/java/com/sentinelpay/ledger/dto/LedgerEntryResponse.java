package com.sentinelpay.ledger.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.sentinelpay.ledger.entity.LedgerEntry;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Ledger read model from the spec. {@code amount} is negative for refunds, so summing the
 * entries of a payment gives what the merchant kept.
 */
public record LedgerEntryResponse(
        UUID entryId,
        UUID paymentId,
        String entryType,
        BigDecimal amount,
        String currency,
        @JsonFormat(shape = JsonFormat.Shape.STRING, timezone = "UTC")
        Instant recordedAt
) {

    public static LedgerEntryResponse from(LedgerEntry entry) {
        return new LedgerEntryResponse(entry.getEntryId(), entry.getPaymentId(), entry.getEntryType().name(),
                entry.getAmount(), entry.getCurrency(), entry.getRecordedAt());
    }
}
