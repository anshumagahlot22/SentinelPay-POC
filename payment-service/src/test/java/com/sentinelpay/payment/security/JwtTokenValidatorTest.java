package com.sentinelpay.payment.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtTokenValidatorTest {

    private static final String SECRET = "my-super-secret-jwt-key-that-should-be-at-least-256-bits-long-for-hs256";
    private static final String OTHER_SECRET = "another-super-secret-jwt-key-that-is-also-256-bits-long-for-hs256";

    private final JwtTokenValidator validator = new JwtTokenValidator(SECRET);
    private final SecretKey signingKey = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));

    @Test
    void constructor_shortSecret_throwsIllegalArgumentException() {
        assertThatThrownBy(() -> new JwtTokenValidator("too-short"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parseAndValidate_validToken_returnsClaims() {
        UUID userId = UUID.randomUUID();
        String token = Jwts.builder()
                .subject("alice")
                .claim("userId", userId.toString())
                .claim("roles", List.of("ROLE_USER", "ROLE_ADMIN"))
                .issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();

        Optional<JwtTokenValidator.JwtClaims> result = validator.parseAndValidate(token);

        assertThat(result).isPresent();
        assertThat(result.get().userId()).isEqualTo(userId);
        assertThat(result.get().username()).isEqualTo("alice");
        assertThat(result.get().roles()).containsExactly("ROLE_USER", "ROLE_ADMIN");
    }

    @Test
    void parseAndValidate_expiredToken_returnsEmpty() {
        String token = Jwts.builder()
                .subject("alice")
                .claim("userId", UUID.randomUUID().toString())
                .claim("roles", List.of("ROLE_USER"))
                .issuedAt(Date.from(Instant.now().minusSeconds(600)))
                .expiration(Date.from(Instant.now().minusSeconds(60)))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();

        assertThat(validator.parseAndValidate(token)).isEmpty();
    }

    @Test
    void parseAndValidate_tamperedSignature_returnsEmpty() {
        SecretKey otherKey = Keys.hmacShaKeyFor(OTHER_SECRET.getBytes(StandardCharsets.UTF_8));
        String token = Jwts.builder()
                .subject("alice")
                .claim("userId", UUID.randomUUID().toString())
                .claim("roles", List.of("ROLE_USER"))
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(otherKey, Jwts.SIG.HS256)
                .compact();

        assertThat(validator.parseAndValidate(token)).isEmpty();
    }

    @Test
    void parseAndValidate_missingOrInvalidUserId_returnsEmpty() {
        String missingUserIdToken = Jwts.builder()
                .subject("alice")
                .claim("roles", List.of("ROLE_USER"))
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();

        String badUserIdToken = Jwts.builder()
                .subject("alice")
                .claim("userId", "not-a-uuid")
                .claim("roles", List.of("ROLE_USER"))
                .expiration(Date.from(Instant.now().plusSeconds(300)))
                .signWith(signingKey, Jwts.SIG.HS256)
                .compact();

        assertThat(validator.parseAndValidate(missingUserIdToken)).isEmpty();
        assertThat(validator.parseAndValidate(badUserIdToken)).isEmpty();
        assertThat(validator.parseAndValidate(null)).isEmpty();
        assertThat(validator.parseAndValidate("   ")).isEmpty();
    }
}
