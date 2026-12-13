package com.sentinelpay.common.util;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Helper to securely hash refresh tokens using SHA-256 before saving them in the database.
 */
public final class TokenHashUtil {

    private TokenHashUtil() {
        // Prevent creating objects of this helper class
    }

    /**
     * Converts a token string into a 64-character SHA-256 hash.
     *
     * @param input the raw string to hash (such as a refresh token)
     * @return 64-character hexadecimal SHA-256 hash string
     */
    public static String sha256(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm not available", e);
        }
    }
}

