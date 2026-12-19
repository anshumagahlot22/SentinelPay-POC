package com.sentinelpay.payment.entity;

import com.sentinelpay.payment.enums.IdempotencyStatus;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IdempotencyKeyTest {

    private static final String HASH = "a".repeat(64);

    private static IdempotencyKey newKey(Duration ttl) {
        return new IdempotencyKey(UUID.randomUUID(), UUID.randomUUID(), HASH, ttl);
    }

    @Test
    void newKey_isPendingAndExpiresAfterTtl() {
        IdempotencyKey key = newKey(Duration.ofHours(24));

        assertThat(key.getStatus()).isEqualTo(IdempotencyStatus.PENDING);
        assertThat(Duration.between(key.getCreatedAt(), key.getExpiresAt())).isEqualTo(Duration.ofHours(24));
    }

    @Test
    void expiryIsMeasuredFromTheGivenClaimTime_notTheWallClock() {
        // Regression: the key used Instant.now() while the service checked expiry with its own
        // Clock, so with a clock that differs from the wall clock a key could never expire.
        Instant claimedAt = Instant.parse("2026-01-01T00:00:00Z");
        IdempotencyKey key = new IdempotencyKey(UUID.randomUUID(), UUID.randomUUID(), HASH,
                Duration.ofHours(24), claimedAt);

        assertThat(key.getCreatedAt()).isEqualTo(claimedAt);
        assertThat(key.isExpired(claimedAt.plus(Duration.ofHours(23)))).isFalse();
        assertThat(key.isExpired(claimedAt.plus(Duration.ofHours(24)))).isTrue();
    }

    @Test
    void isExpired_falseBeforeTtl_trueAtAndAfterTtl() {
        IdempotencyKey key = newKey(Duration.ofHours(24));

        assertThat(key.isExpired(key.getCreatedAt())).isFalse();
        assertThat(key.isExpired(key.getExpiresAt().minusSeconds(1))).isFalse();
        assertThat(key.isExpired(key.getExpiresAt())).isTrue();
        assertThat(key.isExpired(key.getExpiresAt().plusSeconds(1))).isTrue();
    }

    @Test
    void matchesPayload_onlyForSameHash() {
        IdempotencyKey key = newKey(Duration.ofHours(1));

        assertThat(key.matchesPayload(HASH)).isTrue();
        assertThat(key.matchesPayload(HASH.toUpperCase())).isTrue();
        assertThat(key.matchesPayload("b".repeat(64))).isFalse();
    }

    @Test
    void markCompletedAndMarkFailed_changeStatus() {
        IdempotencyKey completed = newKey(Duration.ofHours(1));
        completed.markCompleted();
        assertThat(completed.getStatus()).isEqualTo(IdempotencyStatus.COMPLETED);

        IdempotencyKey failed = newKey(Duration.ofHours(1));
        failed.markFailed();
        assertThat(failed.getStatus()).isEqualTo(IdempotencyStatus.FAILED);
    }

    @Test
    void constructor_rejectsNulls() {
        assertThatThrownBy(() -> new IdempotencyKey(null, UUID.randomUUID(), HASH, Duration.ofHours(1)))
                .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new IdempotencyKey(UUID.randomUUID(), UUID.randomUUID(), HASH, null))
                .isInstanceOf(NullPointerException.class);
    }
}
