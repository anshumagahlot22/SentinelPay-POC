package com.sentinelpay.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import jakarta.persistence.Table;

import org.springframework.data.domain.Persistable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * One refund of a payment. Insert-only: a refund is never edited or deleted, so there are no
 * setters and the row doubles as the audit trail (who refunded how much, and why).
 */
@Entity
@Table(name = "refunds")
public class Refund implements Persistable<UUID> {

    /**
     * The id is assigned in code, so Spring Data cannot tell a new row from an existing one and
     * would call {@code merge} (SELECT, then INSERT or UPDATE). Forcing {@code persist} means a
     * duplicate id always fails with a unique-constraint violation instead of silently
     * overwriting the existing row.
     */
    @Transient
    private boolean isNew = true;

    @Id
    @Column(name = "refund_id", columnDefinition = "UUID")
    private UUID refundId;

    @Column(name = "payment_id", nullable = false, columnDefinition = "UUID")
    private UUID paymentId;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Column(nullable = false, length = 255)
    private String reason;

    @Column(name = "correlation_id", length = 36)
    private String correlationId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "created_by", columnDefinition = "UUID")
    private UUID createdBy;

    protected Refund() {
        // JPA requires no-arg constructor
    }

    public Refund(UUID paymentId, BigDecimal amount, String currency, String reason,
                  String correlationId, UUID createdBy) {
        this.refundId = UUID.randomUUID();
        this.paymentId = Objects.requireNonNull(paymentId, "paymentId");
        this.amount = Objects.requireNonNull(amount, "amount");
        this.currency = Objects.requireNonNull(currency, "currency");
        this.reason = Objects.requireNonNull(reason, "reason");
        this.correlationId = correlationId;
        this.createdBy = createdBy;
        this.createdAt = Instant.now();
    }

    @Override
    public UUID getId() {
        return refundId;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    public UUID getRefundId() { return refundId; }
    public UUID getPaymentId() { return paymentId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public String getReason() { return reason; }
    public String getCorrelationId() { return correlationId; }
    public Instant getCreatedAt() { return createdAt; }
    public UUID getCreatedBy() { return createdBy; }
}
