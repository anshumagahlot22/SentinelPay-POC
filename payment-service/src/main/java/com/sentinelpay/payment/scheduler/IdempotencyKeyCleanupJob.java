package com.sentinelpay.payment.scheduler;

import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.payment.entity.IdempotencyKey;
import com.sentinelpay.payment.entity.Payment;
import com.sentinelpay.payment.enums.IdempotencyStatus;
import com.sentinelpay.payment.enums.PaymentStatus;
import com.sentinelpay.payment.repository.IdempotencyKeyRepository;
import com.sentinelpay.payment.repository.PaymentRepository;
import com.sentinelpay.payment.service.OutboxEventWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Housekeeping for the idempotency table (the documented TTL/cleanup strategy).
 *
 * <ul>
 *   <li><b>Expired keys</b> (older than the TTL, 24h by default) are deleted. A retry after that
 *       is treated as a new request — clients are expected to retry within minutes, not days.</li>
 *   <li><b>Stale PENDING keys</b> mean the service crashed between claiming a key and recording the
 *       bank's answer. The payment is marked FAILED and the key FAILED, so retries stop getting
 *       "in progress" forever and get a clear 503 instead. The bank call carried the paymentId as
 *       its own idempotency reference, so the bank side can be reconciled by paymentId.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "payment.idempotency.cleanup-enabled", havingValue = "true", matchIfMissing = true)
public class IdempotencyKeyCleanupJob {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyKeyCleanupJob.class);

    private final IdempotencyKeyRepository keyRepository;
    private final PaymentRepository paymentRepository;
    private final OutboxEventWriter outboxEventWriter;
    private final Duration staleAfter;
    private final Clock clock;

    public IdempotencyKeyCleanupJob(IdempotencyKeyRepository keyRepository,
                                    PaymentRepository paymentRepository,
                                    OutboxEventWriter outboxEventWriter,
                                    @Value("${payment.idempotency.stale-after:5m}") Duration staleAfter,
                                    Clock clock) {
        this.keyRepository = keyRepository;
        this.paymentRepository = paymentRepository;
        this.outboxEventWriter = outboxEventWriter;
        this.staleAfter = staleAfter;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${payment.idempotency.cleanup-interval:PT10M}",
            initialDelayString = "${payment.idempotency.cleanup-initial-delay:PT1M}")
    @Transactional
    public void run() {
        int stale = failStalePendingKeys();
        int deleted = keyRepository.deleteExpired(clock.instant());
        if (stale > 0 || deleted > 0) {
            log.info("Idempotency cleanup: {} stale PENDING keys failed, {} expired keys deleted", stale, deleted);
        }
    }

    int failStalePendingKeys() {
        Instant cutoff = clock.instant().minus(staleAfter);
        List<IdempotencyKey> stale = keyRepository.findStaleByStatusAndCreatedAtBefore(IdempotencyStatus.PENDING, cutoff);
        for (IdempotencyKey key : stale) {
            Payment payment = paymentRepository.findById(key.getPaymentId()).orElse(null);
            if (payment != null && payment.getStatus() != PaymentStatus.CREATED) {
                // The result was recorded but the key update was lost: keep the stored result.
                key.markCompleted();
                log.warn("Idempotency-Key {} was PENDING but payment {} is already {}; key completed",
                        key.getIdempotencyKey(), key.getPaymentId(), payment.getStatus());
                continue;
            }
            if (payment != null) {
                failInterrupted(payment);
            }
            key.markFailed();
            log.warn("Idempotency-Key {} was stuck in PENDING; payment {} marked FAILED",
                    key.getIdempotencyKey(), key.getPaymentId());
        }
        return stale.size();
    }

    private void failInterrupted(Payment payment) {
        payment.fail("Processing interrupted before the bank answered");
        outboxEventWriter.write(PaymentEvent.PAYMENT_FAILED, payment, payment.getAmount(), payment.getCorrelationId());
    }
}
