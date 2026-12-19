package com.sentinelpay.common.event;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Event published to the {@code payment-events} Kafka topic whenever a payment reaches a
 * state the ledger cares about (captured, declined, failed, refunded).
 *
 * <p>Contract shared by payment-service (producer, via the transactional outbox) and
 * ledger-service (consumer).
 *
 * <ul>
 *   <li>{@code eventId} is unique per event and is the consumer's dedupe key: a redelivered
 *       event carries the same {@code eventId}, so the ledger can safely ignore it.</li>
 *   <li>{@code paymentId} is also the Kafka partition key, so all events of one payment land on
 *       the same partition and are consumed in order.</li>
 *   <li>{@code amount} is the amount this event moves: the charge amount for
 *       {@code PAYMENT_CAPTURED}, the refunded amount (positive) for {@code PAYMENT_REFUNDED}.</li>
 *   <li>{@code status} is the payment status after the event, as a plain string so consumers
 *       don't depend on payment-service's internal enum.</li>
 * </ul>
 */
public record PaymentEvent(
        UUID eventId,
        String eventType,
        UUID paymentId,
        String merchantOrderId,
        String userId,
        BigDecimal amount,
        String currency,
        String status,
        String correlationId,
        @JsonFormat(shape = JsonFormat.Shape.STRING, timezone = "UTC")
        Instant occurredAt
) {

    public static final String TOPIC = "payment-events";

    public static final String PAYMENT_CAPTURED = "PAYMENT_CAPTURED";
    public static final String PAYMENT_DECLINED = "PAYMENT_DECLINED";
    public static final String PAYMENT_FAILED = "PAYMENT_FAILED";
    public static final String PAYMENT_REFUNDED = "PAYMENT_REFUNDED";

    /** Kafka header that carries the request's correlation ID end to end. */
    public static final String CORRELATION_ID_HEADER = "X-Correlation-Id";

    public PaymentEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(amount, "amount");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }
}
