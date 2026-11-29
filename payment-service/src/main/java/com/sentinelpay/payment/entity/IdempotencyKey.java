package com.sentinelpay.payment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey {

    @Id
    @Column(name = "idempotency_key", columnDefinition = "UUID")
    private UUID idempotencyKey;

    @Column(name = "payment_id", nullable = false, columnDefinition = "UUID")
    private UUID paymentId;

    @Column(nullable = false, length = 64)
    private String payloadHash;

    @Column(nullable = false, length = 20)
    private String status;   // PENDING | CHARGED | CONFLICT

    private Instant createdAt;
    private Instant updatedAt;

    @Column(name = "created_by", columnDefinition = "UUID")
    private UUID createdBy;

    @Column(name = "updated_by", columnDefinition = "UUID")
    private UUID updatedBy;

    protected IdempotencyKey() {
        // JPA requires no-arg constructor
    }

    public IdempotencyKey(UUID idempotencyKey, UUID paymentId, String payloadHash, String status) {
        this.idempotencyKey = idempotencyKey;
        this.paymentId = paymentId;
        this.payloadHash = payloadHash;
        this.status = status;
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
    }

    public void markCharged() {
        this.status = "CHARGED";
        this.updatedAt = Instant.now();
    }

    public void markConflict() {
        this.status = "CONFLICT";
        this.updatedAt = Instant.now();
    }

    public void markPending() {
        this.status = "PENDING";
        this.updatedAt = Instant.now();
    }

    public UUID getIdempotencyKey() { return idempotencyKey; }
    public UUID getPaymentId() { return paymentId; }
    public String getPayloadHash() { return payloadHash; }
    public String getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public UUID getCreatedBy() { return createdBy; }
    public UUID getUpdatedBy() { return updatedBy; }

    @PrePersist
    protected void onCreate() {
        this.createdAt = Instant.now();
        this.updatedAt = Instant.now();
        this.createdBy = resolveCurrentUserId();
        this.updatedBy = resolveCurrentUserId();
    }

    @PreUpdate
    protected void onUpdate() {
        this.updatedAt = Instant.now();
        this.updatedBy = resolveCurrentUserId();
    }

    private UUID resolveCurrentUserId() {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof String principal) {
                return UUID.fromString(principal);
            }
        } catch (Exception ignored) {
            // ignored
        }
        return null;
    }
}