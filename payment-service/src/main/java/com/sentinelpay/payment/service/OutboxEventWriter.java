package com.sentinelpay.payment.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.payment.entity.Outbox;
import com.sentinelpay.payment.entity.Payment;
import com.sentinelpay.payment.repository.OutboxRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Writes a {@link PaymentEvent} into the outbox table. Must run inside the same transaction that
 * changes the payment (enforced with {@code MANDATORY}): either the status change and its event
 * are both committed, or neither is. {@code OutboxPublisher} later moves outbox rows to Kafka.
 */
@Component
public class OutboxEventWriter {

    private final OutboxRepository outboxRepository;
    private final ObjectMapper objectMapper;

    public OutboxEventWriter(OutboxRepository outboxRepository, ObjectMapper objectMapper) {
        this.outboxRepository = outboxRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public PaymentEvent write(String eventType, Payment payment, BigDecimal amount, String correlationId) {
        PaymentEvent event = new PaymentEvent(
                UUID.randomUUID(),
                eventType,
                payment.getPaymentId(),
                payment.getMerchantOrderId(),
                payment.getUserId().toString(),
                amount,
                payment.getCurrency(),
                payment.getStatus().name(),
                correlationId,
                Instant.now());
        try {
            outboxRepository.save(new Outbox(eventType, payment.getPaymentId(),
                    objectMapper.writeValueAsString(event)));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not serialize " + eventType + " event", e);
        }
        return event;
    }
}
