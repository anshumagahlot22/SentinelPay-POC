package com.sentinelpay.ledger.service;

import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.ledger.entity.LedgerEntry;
import com.sentinelpay.ledger.entity.LedgerEntryType;
import com.sentinelpay.ledger.repository.LedgerEntryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Turns payment events into ledger entries.
 *
 * <ul>
 *   <li>{@code PAYMENT_CAPTURED} → a CHARGE entry with the positive amount</li>
 *   <li>{@code PAYMENT_REFUNDED} → a REFUND entry with the amount negated</li>
 *   <li>anything else (declined, failed) moves no money → nothing is written</li>
 * </ul>
 *
 * Idempotency comes from the unique {@code event_id} column: see
 * {@link LedgerEntryRepository#insertIfAbsent}.
 */
@Service
public class LedgerService {

    private static final Logger log = LoggerFactory.getLogger(LedgerService.class);

    private final LedgerEntryRepository repository;
    private final Clock clock;

    public LedgerService(LedgerEntryRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional
    public RecordOutcome record(PaymentEvent event) {
        LedgerEntryType type = entryTypeFor(event.eventType());
        if (type == null) {
            log.info("Event {} ({}) for payment {} moves no money; nothing to record",
                    event.eventId(), event.eventType(), event.paymentId());
            return RecordOutcome.IGNORED;
        }
        validate(event);

        BigDecimal signedAmount = type == LedgerEntryType.REFUND ? event.amount().negate() : event.amount();
        int inserted = repository.insertIfAbsent(
                UUID.randomUUID(),
                event.eventId(),
                event.paymentId(),
                event.userId(),
                event.merchantOrderId(),
                type.name(),
                signedAmount,
                event.currency().toUpperCase(Locale.ROOT),
                event.correlationId(),
                event.occurredAt(),
                clock.instant());

        if (inserted == 0) {
            log.info("Duplicate event {} for payment {} ignored: already in the ledger",
                    event.eventId(), event.paymentId());
            return RecordOutcome.DUPLICATE;
        }
        log.info("Recorded {} of {} {} for payment {} (event {})",
                type, signedAmount, event.currency(), event.paymentId(), event.eventId());
        return RecordOutcome.RECORDED;
    }

    static LedgerEntryType entryTypeFor(String eventType) {
        return switch (eventType) {
            case PaymentEvent.PAYMENT_CAPTURED -> LedgerEntryType.CHARGE;
            case PaymentEvent.PAYMENT_REFUNDED -> LedgerEntryType.REFUND;
            default -> null;
        };
    }

    private static void validate(PaymentEvent event) {
        if (event.amount().signum() <= 0) {
            throw new InvalidPaymentEventException("Event " + event.eventId() + " has a non-positive amount");
        }
        if (!StringUtils.hasText(event.currency()) || event.currency().length() != 3) {
            throw new InvalidPaymentEventException("Event " + event.eventId() + " has no valid currency");
        }
    }

    @Transactional(readOnly = true)
    public List<LedgerEntry> entriesForPayment(UUID paymentId) {
        return repository.findByPaymentIdOrderByRecordedAtAscEntryIdAsc(paymentId);
    }

    @Transactional(readOnly = true)
    public Page<LedgerEntry> allEntries(Pageable pageable) {
        return repository.findAllBy(pageable);
    }
}
