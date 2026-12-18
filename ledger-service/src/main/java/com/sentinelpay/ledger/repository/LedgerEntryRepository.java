package com.sentinelpay.ledger.repository;

import com.sentinelpay.ledger.entity.LedgerEntry;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Ledger access. It extends the bare {@link Repository} marker on purpose, not
 * {@code JpaRepository}: that way {@code save}, {@code delete} and {@code deleteAll} simply do not
 * exist, and the append-only rule is enforced by the type system.
 */
public interface LedgerEntryRepository extends Repository<LedgerEntry, UUID> {

    /**
     * Appends an entry unless one with the same {@code eventId} already exists.
     *
     * <p>{@code ON CONFLICT (event_id) DO NOTHING} makes the dedupe a single atomic statement:
     * two consumers handling the same redelivered event at the same moment cannot both insert,
     * and the loser does not get an exception that would roll back its transaction.
     *
     * @return 1 if the entry was written, 0 if the event had already been recorded
     */
    @Modifying
    @Query(value = """
            INSERT INTO ledger_entries (entry_id, event_id, payment_id, user_id, merchant_order_id,
                                        entry_type, amount, currency, correlation_id, occurred_at, recorded_at)
            VALUES (:entryId, :eventId, :paymentId, :userId, :merchantOrderId,
                    :entryType, :amount, :currency, :correlationId, :occurredAt, :recordedAt)
            ON CONFLICT (event_id) DO NOTHING
            """, nativeQuery = true)
    int insertIfAbsent(@Param("entryId") UUID entryId,
                       @Param("eventId") UUID eventId,
                       @Param("paymentId") UUID paymentId,
                       @Param("userId") String userId,
                       @Param("merchantOrderId") String merchantOrderId,
                       @Param("entryType") String entryType,
                       @Param("amount") BigDecimal amount,
                       @Param("currency") String currency,
                       @Param("correlationId") String correlationId,
                       @Param("occurredAt") Instant occurredAt,
                       @Param("recordedAt") Instant recordedAt);

    List<LedgerEntry> findByPaymentIdOrderByRecordedAtAscEntryIdAsc(UUID paymentId);

    Page<LedgerEntry> findAllBy(Pageable pageable);

    long countByEventId(UUID eventId);
}
