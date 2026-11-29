package com.sentinelpay.payment.entity;

import com.sentinelpay.payment.enums.PaymentStatus;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payments")
public class Payment {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "payment_id", columnDefinition = "UUID")
    private UUID paymentId;

    @Column(name = "user_id", nullable = false, columnDefinition = "UUID")
    private UUID userId;

    @Column(nullable = false, precision = 19, scale = 4)
    private BigDecimal amount;

    @Column(nullable = false, length = 3)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PaymentStatus status;

    @Column(nullable = false, length = 64)
    private String cardToken;

    @Column(nullable = false, length = 20)
    private String maskedCard;

    @Column(name = "correlation_id", length = 36)
    private String correlationId;

    @Version
    @Column(name = "version", nullable = false)
    private Integer version;

    private Instant createdAt;
    private Instant updatedAt;

    @Column(name = "created_by", columnDefinition = "UUID")
    private UUID createdBy;

    @Column(name = "updated_by", columnDefinition = "UUID")
    private UUID updatedBy;

    protected Payment() {
        // JPA requires no-arg constructor
    }

    public Payment(UUID userId, BigDecimal amount, String currency, PaymentStatus status,
                   String cardToken, String maskedCard, String correlationId) {
        this.userId = userId;
        this.amount = amount;
        this.currency = currency;
        this.status = status;
        this.cardToken = cardToken;
        this.maskedCard = maskedCard;
        this.correlationId = correlationId;
    }

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
        this.createdBy = resolveCurrentUserId();
        this.updatedBy = resolveCurrentUserId();
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
        this.updatedBy = resolveCurrentUserId();
    }

    public void authorize() {
        if (this.status.canTransitionTo(PaymentStatus.AUTHORIZED)) {
            this.status = PaymentStatus.AUTHORIZED;
        }
    }

    public void capture() {
        if (this.status.canTransitionTo(PaymentStatus.CAPTURED)) {
            this.status = PaymentStatus.CAPTURED;
        }
    }

    public void decline() {
        this.status = PaymentStatus.DECLINED;
    }

    public void fail() {
        this.status = PaymentStatus.FAILED;
    }

    public void refund() {
        if (this.status.canTransitionTo(PaymentStatus.REFUNDED)) {
            this.status = PaymentStatus.REFUNDED;
        }
    }

    public UUID getPaymentId() { return paymentId; }
    public UUID getUserId() { return userId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public PaymentStatus getStatus() { return status; }
    public String getCardToken() { return cardToken; }
    public String getMaskedCard() { return maskedCard; }
    public String getCorrelationId() { return correlationId; }
    public Integer getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public UUID getCreatedBy() { return createdBy; }
    public UUID getUpdatedBy() { return updatedBy; }

    private UUID resolveCurrentUserId() {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof String principal) {
                return UUID.fromString(principal);
            }
        } catch (Exception ignored) {
            // log.debug("Could not resolve current user ID for audit", ignored);
        }
        return null;
    }
}