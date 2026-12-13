package com.sentinelpay.common.util;

import java.util.Objects;

/**
 * Utility for masking card numbers (PAN) so raw card numbers are never stored, logged, or returned.
 * Standard display format: {@code **** **** **** 1234}.
 */
public final class CardMaskingUtil {

    private static final String MASK_PREFIX = "**** **** **** ";
    private static final String FALLBACK_MASK = "**** **** **** ****";

    private CardMaskingUtil() {
        // Prevent instantiation of utility class
    }

    /**
     * Builds a masked card display string from the last 4 digits.
     *
     * @param last4 the last 4 numeric digits of the card
     * @return formatted masked card string (e.g. {@code **** **** **** 4242})
     * @throws IllegalArgumentException if {@code last4} is null or not exactly 4 digits
     */
    public static String maskFromLast4(String last4) {
        if (last4 == null || !last4.matches("\\d{4}")) {
            throw new IllegalArgumentException("last4 must be exactly 4 numeric digits");
        }
        return MASK_PREFIX + last4;
    }

    /**
     * Masks a raw PAN or card string by keeping only the last 4 digits.
     * Never exposes leading digits; returns {@code **** **** **** ****} if fewer than 4 digits exist.
     *
     * @param rawCardNumber raw card number (may contain spaces or dashes)
     * @return masked card display string
     */
    public static String maskPan(String rawCardNumber) {
        if (Objects.isNull(rawCardNumber)) {
            return FALLBACK_MASK;
        }
        String digitsOnly = rawCardNumber.replaceAll("\\D", "");
        if (digitsOnly.length() < 4) {
            return FALLBACK_MASK;
        }
        String last4 = digitsOnly.substring(digitsOnly.length() - 4);
        return MASK_PREFIX + last4;
    }
}
