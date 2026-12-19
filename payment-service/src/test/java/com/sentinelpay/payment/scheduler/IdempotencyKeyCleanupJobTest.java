package com.sentinelpay.payment.scheduler;

import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.payment.entity.IdempotencyKey;
import com.sentinelpay.payment.entity.Payment;
import com.sentinelpay.payment.enums.IdempotencyStatus;
import com.sentinelpay.payment.enums.PaymentStatus;
import com.sentinelpay.payment.repository.IdempotencyKeyRepository;
import com.sentinelpay.payment.repository.PaymentRepository;
import com.sentinelpay.payment.service.OutboxEventWriter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyKeyCleanupJobTest {

    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

    @Mock IdempotencyKeyRepository keyRepository;
    @Mock PaymentRepository paymentRepository;
    @Mock OutboxEventWriter outboxEventWriter;

    private IdempotencyKeyCleanupJob job;

    @BeforeEach
    void setUp() {
        job = new IdempotencyKeyCleanupJob(keyRepository, paymentRepository, outboxEventWriter,
                Duration.ofMinutes(5), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static Payment payment(PaymentStatus target) {
        Payment p = new Payment(UUID.randomUUID(), new BigDecimal("10.00"), "USD", PaymentStatus.CREATED,
                "tok", "**** **** **** 4242", "corr-1", "ORD-1", null, "VISA");
        ReflectionTestUtils.setField(p, "paymentId", UUID.randomUUID());
        if (target == PaymentStatus.CAPTURED) {
            p.authorize();
            p.capture();
        }
        return p;
    }

    @Test
    void stalePendingKey_failsThePaymentAndPublishesPaymentFailed() {
        Payment stuck = payment(PaymentStatus.CREATED);
        IdempotencyKey key = new IdempotencyKey(UUID.randomUUID(), stuck.getPaymentId(), "hash", Duration.ofHours(24));
        when(keyRepository.findStaleByStatusAndCreatedAtBefore(IdempotencyStatus.PENDING, NOW.minus(Duration.ofMinutes(5))))
                .thenReturn(List.of(key));
        when(paymentRepository.findById(stuck.getPaymentId())).thenReturn(Optional.of(stuck));

        job.run();

        assertThat(stuck.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(key.getStatus()).isEqualTo(IdempotencyStatus.FAILED);
        verify(outboxEventWriter).write(eq(PaymentEvent.PAYMENT_FAILED), eq(stuck), any(BigDecimal.class), anyString());
        verify(keyRepository).deleteExpired(NOW);
    }

    @Test
    void stalePendingKey_whosePaymentAlreadyFinished_completesTheKey() {
        Payment done = payment(PaymentStatus.CAPTURED);
        IdempotencyKey key = new IdempotencyKey(UUID.randomUUID(), done.getPaymentId(), "hash", Duration.ofHours(24));
        when(keyRepository.findStaleByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of(key));
        when(paymentRepository.findById(done.getPaymentId())).thenReturn(Optional.of(done));

        job.run();

        assertThat(done.getStatus()).isEqualTo(PaymentStatus.CAPTURED);
        assertThat(key.getStatus()).isEqualTo(IdempotencyStatus.COMPLETED);
        verify(outboxEventWriter, never()).write(any(), any(), any(), any());
    }

    @Test
    void nothingStale_stillDeletesExpiredKeys() {
        when(keyRepository.findStaleByStatusAndCreatedAtBefore(any(), any())).thenReturn(List.of());

        job.run();

        verify(keyRepository).deleteExpired(NOW);
        verify(outboxEventWriter, never()).write(any(), any(), any(), any());
    }
}
