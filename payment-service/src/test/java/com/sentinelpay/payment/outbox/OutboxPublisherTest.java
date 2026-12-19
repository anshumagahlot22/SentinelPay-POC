package com.sentinelpay.payment.outbox;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.payment.entity.Outbox;
import com.sentinelpay.payment.repository.OutboxRepository;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OutboxPublisherTest {

    private static final Instant NOW = Instant.parse("2026-12-19T10:00:00Z");

    private final OutboxRepository repository = mock(OutboxRepository.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private OutboxPublisher publisher;

    @BeforeEach
    void setUp() {
        publisher = new OutboxPublisher(repository, kafka, new ObjectMapper(), mock(PlatformTransactionManager.class),
                Clock.fixed(NOW, ZoneOffset.UTC), PaymentEvent.TOPIC, 50, Duration.ofSeconds(1));
    }

    private static Outbox row(UUID paymentId, String correlationId) {
        String payload = """
                {"eventId":"%s","eventType":"PAYMENT_CAPTURED","paymentId":"%s","correlationId":"%s","amount":10.00}
                """.formatted(UUID.randomUUID(), paymentId, correlationId);
        return new Outbox(PaymentEvent.PAYMENT_CAPTURED, paymentId, payload);
    }

    private static CompletableFuture<SendResult<String, String>> ack(ProducerRecord<String, String> record) {
        RecordMetadata meta = new RecordMetadata(new TopicPartition(PaymentEvent.TOPIC, 1), 7, 0, 0, 0, 0);
        return CompletableFuture.completedFuture(new SendResult<>(record, meta));
    }

    @Test
    @SuppressWarnings("unchecked")
    void sendsKeyedByPaymentId_withCorrelationHeader_andMarksPublished() {
        UUID paymentId = UUID.randomUUID();
        Outbox row = row(paymentId, "corr-42");
        when(repository.lockNextBatch(anyInt())).thenReturn(List.of(row));
        when(kafka.send(any(ProducerRecord.class))).thenAnswer(inv -> ack(inv.getArgument(0)));

        int published = publisher.publishBatch();

        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(sent.capture());
        ProducerRecord<String, String> record = sent.getValue();
        assertThat(record.topic()).isEqualTo(PaymentEvent.TOPIC);
        assertThat(record.key()).isEqualTo(paymentId.toString());
        assertThat(new String(record.headers().lastHeader(PaymentEvent.CORRELATION_ID_HEADER).value(),
                StandardCharsets.UTF_8)).isEqualTo("corr-42");
        assertThat(record.headers().lastHeader(OutboxPublisher.EVENT_TYPE_HEADER)).isNotNull();
        assertThat(published).isEqualTo(1);
        assertThat(row.isProcessed()).isTrue();
        assertThat(row.getPublishedAt()).isEqualTo(NOW);
    }

    @Test
    @SuppressWarnings("unchecked")
    void failedSend_stopsTheBatch_soLaterEventsCannotOvertake() {
        Outbox first = row(UUID.randomUUID(), "c1");
        Outbox second = row(UUID.randomUUID(), "c2");
        Outbox third = row(UUID.randomUUID(), "c3");
        when(repository.lockNextBatch(anyInt())).thenReturn(List.of(first, second, third));
        when(kafka.send(any(ProducerRecord.class)))
                .thenAnswer(inv -> ack(inv.getArgument(0)))
                .thenReturn(CompletableFuture.failedFuture(new RuntimeException("broker down")));

        int published = publisher.publishBatch();

        assertThat(published).isZero();                    // signals the poll loop to stop for now
        assertThat(first.isProcessed()).isTrue();
        assertThat(second.isProcessed()).isFalse();
        assertThat(second.getPublishAttempts()).isEqualTo(1);
        assertThat(third.isProcessed()).isFalse();
        assertThat(third.getPublishAttempts()).isZero();   // never tried
        verify(kafka, times(2)).send(any(ProducerRecord.class));
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptyOutbox_sendsNothing() {
        when(repository.lockNextBatch(anyInt())).thenReturn(List.of());

        assertThat(publisher.publishBatch()).isZero();
        verify(kafka, never()).send(any(ProducerRecord.class));
    }
}
