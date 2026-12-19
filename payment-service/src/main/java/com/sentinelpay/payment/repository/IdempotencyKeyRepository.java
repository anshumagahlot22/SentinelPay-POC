package com.sentinelpay.payment.repository;

import com.sentinelpay.payment.entity.IdempotencyKey;
import com.sentinelpay.payment.enums.IdempotencyStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {

    Optional<IdempotencyKey> findById(UUID idempotencyKey);

    List<IdempotencyKey> findByPaymentId(UUID paymentId);

    /** Finds keys stuck in a status since before {@code cutoff}, e.g. PENDING after a crash mid-flight. */
    @Query("SELECT k FROM IdempotencyKey k WHERE k.status = :status AND k.createdAt < :cutoff")
    List<IdempotencyKey> findStaleByStatusAndCreatedAtBefore(
            @Param("status") IdempotencyStatus status,
            @Param("cutoff") Instant cutoff);

    /** TTL cleanup: removes keys whose retention window has passed. Returns rows deleted. */
    @Modifying
    @Query("DELETE FROM IdempotencyKey k WHERE k.expiresAt < :now")
    int deleteExpired(@Param("now") Instant now);

    /** Removes one key only if it has expired; used before re-using an expired key. */
    @Modifying
    @Query("DELETE FROM IdempotencyKey k WHERE k.idempotencyKey = :key AND k.expiresAt <= :now")
    int deleteIfExpired(@Param("key") UUID key, @Param("now") Instant now);
}
