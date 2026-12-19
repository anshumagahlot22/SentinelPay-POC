package com.sentinelpay.ledger.kafka;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.ledger.security.CorrelationIdFilter;
import com.sentinelpay.ledger.service.InvalidPaymentEventException;
import com.sentinelpay.ledger.service.LedgerService;
import com.sentinelpay.ledger.service.RecordOutcome;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * Consumes {@code payment-events}. The value is read as a plain String and parsed here, not by a
 * Kafka deserializer, so a malformed message surfaces as an {@link InvalidPaymentEventException}
 * that the error handler can send to the dead-letter topic, instead of a deserializer failure
 * that would stall the partition.
 *
 * <p>The offset is committed only after {@link LedgerService#record} returns (ack mode RECORD).
 * If the service crashes in between, Kafka redelivers the event and the unique eventId turns the
 * redelivery into a no-op: at-least-once delivery, exactly-once effect.
 */
@Component
public class PaymentEventListener {

    private static final Logger log = LoggerFactory.getLogger(PaymentEventListener.class);

    private final LedgerService ledgerService;
    private final ObjectMapper objectMapper;

    public PaymentEventListener(LedgerService ledgerService, ObjectMapper objectMapper) {
        this.ledgerService = ledgerService;
        this.objectMapper = objectMapper;
    }

    @KafkaListener(id = "ledger-payment-events",
            topics = "${ledger.kafka.topic}",
            concurrency = "${ledger.kafka.concurrency:3}")
    public void onPaymentEvent(ConsumerRecord<String, String> record) {
        String correlationId = headerValue(record, PaymentEvent.CORRELATION_ID_HEADER);
        MDC.put(CorrelationIdFilter.CORRELATION_ID_MDC_KEY, correlationId != null ? correlationId : "N/A");
        try {
            PaymentEvent event = parse(record);
            if (correlationId == null && event.correlationId() != null) {
                MDC.put(CorrelationIdFilter.CORRELATION_ID_MDC_KEY, event.correlationId());
            }
            RecordOutcome outcome = ledgerService.record(event);
            log.debug("Event {} from partition {} offset {}: {}",
                    event.eventId(), record.partition(), record.offset(), outcome);
        } finally {
            MDC.remove(CorrelationIdFilter.CORRELATION_ID_MDC_KEY);
        }
    }

    private PaymentEvent parse(ConsumerRecord<String, String> record) {
        if (record.value() == null) {
            throw new InvalidPaymentEventException("Empty message at offset " + record.offset());
        }
        try {
            return objectMapper.readValue(record.value(), PaymentEvent.class);
        } catch (JsonProcessingException e) {
            // Jackson wraps the record's own null checks (missing eventId etc.) in this too.
            throw new InvalidPaymentEventException("Unreadable payment event at partition "
                    + record.partition() + " offset " + record.offset(), e);
        }
    }

    private static String headerValue(ConsumerRecord<String, String> record, String name) {
        Header header = record.headers().lastHeader(name);
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }
}
