package com.sentinelpay.payment.entity;

import com.sentinelpay.payment.enums.PaymentStatus;
import com.sentinelpay.payment.exception.InvalidStateTransitionException;
import com.sentinelpay.payment.exception.RefundAmountExceededException;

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

    @Column(name = "merchant_order_id", length = 64)
    private String merchantOrderId;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "brand", length = 20)
    private String brand;

    @Column(name = "failure_reason", length = 255)
    private String failureReason;

    /** Running total of money given back; never exceeds {@link #amount} (also a DB CHECK). */
    @Column(name = "refunded_amount", nullable = false, precision = 19, scale = 4)
    private BigDecimal refundedAmount = BigDecimal.ZERO;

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
                   String cardToken, String maskedCard, String correlationId,
                   String merchantOrderId, String description, String brand) {
        this.userId = userId;
        this.amount = amount;
        this.currency = currency;
        this.status = status;
        this.cardToken = cardToken;
        this.maskedCard = maskedCard;
        this.correlationId = correlationId;
        this.merchantOrderId = merchantOrderId;
        this.description = description;
        this.brand = brand;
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
        transitionTo(PaymentStatus.AUTHORIZED);
    }

    public void capture() {
        transitionTo(PaymentStatus.CAPTURED);
    }

    /**
     * Bank rejected the payment. DECLINED is final — callers must never retry it.
     *
     * @param reason human-readable decline reason (must not contain card data)
     */
    public void decline(String reason) {
        transitionTo(PaymentStatus.DECLINED);
        this.failureReason = reason;
    }

    /**
     * Internal/infrastructure failure (timeout, circuit open, bank 5xx).
     *
     * @param reason human-readable failure reason (must not contain card data)
     */
    public void fail(String reason) {
        transitionTo(PaymentStatus.FAILED);
        this.failureReason = reason;
    }

    /**
     * Gives back {@code refundAmount} of a captured payment. Partial refunds are allowed; the payment
     * becomes REFUNDED once the refunded total reaches the original amount.
     *
     * @throws InvalidStateTransitionException if the payment holds no captured money
     * @throws RefundAmountExceededException   if the refund would exceed what is left to refund
     */
    public void refund(BigDecimal refundAmount) {
        if (refundAmount == null || refundAmount.signum() <= 0) {
            throw new IllegalArgumentException("refund amount must be greater than zero");
        }
        if (!status.isRefundable()) {
            throw new InvalidStateTransitionException(
                    "Invalid state transition from " + status + " to " + PaymentStatus.REFUNDED);
        }
        BigDecimal newTotal = refundedAmount.add(refundAmount);
        if (newTotal.compareTo(amount) > 0) {
            throw new RefundAmountExceededException("Refund of " + refundAmount.toPlainString()
                    + " exceeds the refundable balance of " + getRefundableAmount().toPlainString());
        }
        transitionTo(newTotal.compareTo(amount) == 0 ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED);
        this.refundedAmount = newTotal;
    }

    /** Money that can still be refunded. */
    public BigDecimal getRefundableAmount() {
        return amount.subtract(refundedAmount);
    }

    /**
     * Single choke point for every status change: enforces the {@link PaymentStatus} state machine
     * so no method can move a payment into an illegal state.
     */
    private void transitionTo(PaymentStatus next) {
        if (!this.status.canTransitionTo(next)) {
            throw new InvalidStateTransitionException(
                    "Invalid state transition from " + this.status + " to " + next);
        }
        this.status = next;
    }

    public UUID getPaymentId() { return paymentId; }
    public UUID getUserId() { return userId; }
    public BigDecimal getAmount() { return amount; }
    public String getCurrency() { return currency; }
    public PaymentStatus getStatus() { return status; }
    public String getCardToken() { return cardToken; }
    public String getMaskedCard() { return maskedCard; }
    public String getCorrelationId() { return correlationId; }
    public String getMerchantOrderId() { return merchantOrderId; }
    public String getDescription() { return description; }
    public String getBrand() { return brand; }
    public String getFailureReason() { return failureReason; }
    public BigDecimal getRefundedAmount() { return refundedAmount; }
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