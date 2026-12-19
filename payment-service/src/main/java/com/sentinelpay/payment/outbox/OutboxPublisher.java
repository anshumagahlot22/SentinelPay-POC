package com.sentinelpay.payment.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.payment.entity.Outbox;
import com.sentinelpay.payment.repository.OutboxRepository;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Transactional outbox relay: moves rows from the {@code outbox} table to the
 * {@code payment-events} Kafka topic.
 *
 * <ul>
 *   <li>Each poll locks the oldest unpublished rows ({@code FOR UPDATE SKIP LOCKED}), sends them
 *       in id order and waits for Kafka's acknowledgement ({@code acks=all}) before marking a row
 *       published. The marks commit with the same transaction that holds the lock.</li>
 *   <li>Message key = paymentId, so every event of one payment goes to the same partition and
 *       is consumed in order. Headers carry the correlation ID, event ID and event type.</li>
 *   <li>If a send fails the batch stops there (a later event of the same payment must not
 *       overtake an earlier one) and the row is retried on the next poll.</li>
 *   <li>A crash after Kafka acknowledged but before the commit re-sends the row after restart.
 *       That is at-least-once delivery; the ledger drops the duplicate by its {@code eventId}.</li>
 * </ul>
 */
@Component
@ConditionalOnProperty(name = "payment.outbox.publisher.enabled", havingValue = "true", matchIfMissing = true)
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);
    static final String EVENT_ID_HEADER = "eventId";
    static final String EVENT_TYPE_HEADER = "eventType";

    private final OutboxRepository outboxRepository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final String topic;
    private final int batchSize;
    private final Duration sendTimeout;

    public OutboxPublisher(OutboxRepository outboxRepository,
                           KafkaTemplate<String, String> kafkaTemplate,
                           ObjectMapper objectMapper,
                           PlatformTransactionManager transactionManager,
                           Clock clock,
                           @Value("${payment.outbox.topic:" + PaymentEvent.TOPIC + "}") String topic,
                           @Value("${payment.outbox.batch-size:50}") int batchSize,
                           @Value("${payment.outbox.send-timeout:10s}") Duration sendTimeout) {
        this.outboxRepository = outboxRepository;
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.topic = topic;
        this.batchSize = batchSize;
        this.sendTimeout = sendTimeout;
    }

    @Scheduled(fixedDelayString = "${payment.outbox.poll-interval-ms:500}",
            initialDelayString = "${payment.outbox.initial-delay-ms:2000}")
    public void poll() {
        try {
            int published;
            do {
                published = publishBatch();
            } while (published == batchSize);   // a full batch means more rows may be waiting
        } catch (RuntimeException e) {
            log.error("Outbox poll failed: {}", e.getMessage(), e);
        }
    }

    /**
     * Publishes up to one batch in one transaction.
     *
     * @return how many rows were published (fewer than the batch size means stop for now)
     */
    public int publishBatch() {
        Integer published = tx.execute(status -> {
            List<Outbox> rows = outboxRepository.lockNextBatch(batchSize);
            int sent = 0;
            for (Outbox row : rows) {
                if (!send(row)) {
                    break;
                }
                sent++;
            }
            return sent == rows.size() ? sent : -1;
        });
        return published == null || published < 0 ? 0 : published;
    }

    private boolean send(Outbox row) {
        String correlationId = correlationIdOf(row);
        if (correlationId != null) {
            MDC.put("correlationId", correlationId);
        }
        try {
            ProducerRecord<String, String> record =
                    new ProducerRecord<>(topic, row.getAggregateId().toString(), row.getPayload());
            if (correlationId != null) {
                record.headers().add(PaymentEvent.CORRELATION_ID_HEADER, correlationId.getBytes(StandardCharsets.UTF_8));
            }
            String eventId = field(row, "eventId");
            if (eventId != null) {
                record.headers().add(EVENT_ID_HEADER, eventId.getBytes(StandardCharsets.UTF_8));
            }
            record.headers().add(EVENT_TYPE_HEADER, row.getEventType().getBytes(StandardCharsets.UTF_8));

            var result = kafkaTemplate.send(record).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS);
            row.markPublished(clock.instant());
            log.info("Published outbox row {} ({}) for payment {} to partition {} offset {}",
                    row.getId(), row.getEventType(), row.getAggregateId(),
                    result.getRecordMetadata().partition(), result.getRecordMetadata().offset());
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            row.recordFailedAttempt();
            return false;
        } catch (Exception e) {
            row.recordFailedAttempt();
            log.warn("Could not publish outbox row {} for payment {} (attempt {}): {}",
                    row.getId(), row.getAggregateId(), row.getPublishAttempts(), e.getMessage());
            return false;
        } finally {
            MDC.remove("correlationId");
        }
    }

    private String correlationIdOf(Outbox row) {
        return field(row, "correlationId");
    }

    private String field(Outbox row, String name) {
        try {
            JsonNode node = objectMapper.readTree(row.getPayload()).get(name);
            return node == null || node.isNull() ? null : node.asText();
        } catch (Exception e) {
            return null;
        }
    }
}
