package com.sentinelpay.payment.repository;

import com.sentinelpay.payment.entity.IdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {

    Optional<IdempotencyKey> findById(UUID idempotencyKey);

    List<IdempotencyKey> findByPaymentId(UUID paymentId);

    @Query("SELECT k FROM IdempotencyKey k WHERE k.status = :status AND k.createdAt < :cutoff")
    List<IdempotencyKey> findStaleByStatusAndCreatedAtBefore(
            @Param("status") String status,
            @Param("cutoff") Instant cutoff);
}