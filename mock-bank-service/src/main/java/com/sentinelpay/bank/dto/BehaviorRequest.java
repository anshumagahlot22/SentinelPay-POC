package com.sentinelpay.bank.dto;

import com.sentinelpay.bank.config.BankMode;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * Body of {@code PUT /api/v1/bank/admin/behavior}.
 *
 * @param mode    new mode
 * @param delayMs optional delay for SLOW mode, in milliseconds (kept under one minute)
 */
public record BehaviorRequest(@NotNull BankMode mode, @Min(0) @Max(60_000) Long delayMs) {
}
