package com.sentinelpay.bank.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Startup behaviour of the mock bank.
 *
 * @param mode  starting mode, SUCCESS by default
 * @param delay how long SLOW mode waits before answering, 10s by default
 */
@ConfigurationProperties(prefix = "mock-bank")
public record MockBankProperties(
        @DefaultValue("SUCCESS") BankMode mode,
        @DefaultValue("10s") Duration delay
) {
}
