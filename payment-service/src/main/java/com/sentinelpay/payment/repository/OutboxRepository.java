package com.sentinelpay.payment.repository;

import com.sentinelpay.payment.entity.Outbox;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface OutboxRepository extends JpaRepository<Outbox, Long> {

    List<Outbox> findByProcessedFalseOrderByCreatedAtAsc();

    /**
     * Locks the oldest unpublished rows for the current transaction. {@code SKIP LOCKED} lets a
     * second publisher instance take the next rows instead of waiting, so two instances never
     * send the same row at the same time.
     */
    @Query(value = "SELECT * FROM outbox WHERE processed = FALSE ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED",
            nativeQuery = true)
    List<Outbox> lockNextBatch(@Param("limit") int limit);
}
