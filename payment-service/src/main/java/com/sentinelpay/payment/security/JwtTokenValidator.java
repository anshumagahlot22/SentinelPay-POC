package com.sentinelpay.payment.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Validates incoming HS256 JWT access tokens issued by auth-service and extracts claims in a single pass.
 * Performs cryptographic verification locally (stateless defense-in-depth, zero runtime calls to auth-service).
 */
@Component
public class JwtTokenValidator {

    private static final Logger log = LoggerFactory.getLogger(JwtTokenValidator.class);

    private final SecretKey secretKey;

    public JwtTokenValidator(@Value("${jwt.secret}") String secret) {
        if (!StringUtils.hasText(secret) || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("jwt.secret must be at least 256 bits (32 bytes) for HS256");
        }
        this.secretKey = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Validates the token signature, expiration, and required claims, returning parsed claims if valid.
     *
     * @param token compact JWT string
     * @return {@link Optional} containing parsed {@link JwtClaims}, or empty if invalid/expired
     */
    public Optional<JwtClaims> parseAndValidate(String token) {
        if (!StringUtils.hasText(token)) {
            return Optional.empty();
        }
        try {
            Claims claims = Jwts.parser()
                    .verifyWith(secretKey)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload();

            String subject = claims.getSubject();
            String userIdRaw = claims.get("userId", String.class);
            if (!StringUtils.hasText(subject) || !StringUtils.hasText(userIdRaw)) {
                log.warn("JWT missing required subject or userId claim");
                return Optional.empty();
            }

            UUID userId = UUID.fromString(userIdRaw);
            List<String> roles = extractRoles(claims);
            return Optional.of(new JwtClaims(userId, subject, roles));
        } catch (ExpiredJwtException e) {
            log.warn("JWT token expired: {}", e.getMessage());
        } catch (JwtException | IllegalArgumentException e) {
            log.warn("Invalid JWT token: {}", e.getMessage());
        }
        return Optional.empty();
    }

    private List<String> extractRoles(Claims claims) {
        Object rawRoles = claims.get("roles");
        if (rawRoles instanceof List<?> list) {
            return list.stream()
                    .filter(String.class::isInstance)
                    .map(String.class::cast)
                    .toList();
        }
        if (rawRoles instanceof String str && StringUtils.hasText(str)) {
            return Arrays.stream(str.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
        }
        return Collections.emptyList();
    }

    /**
     * Immutable container for validated JWT principal claims.
     */
    public record JwtClaims(UUID userId, String username, List<String> roles) {
    }
}
