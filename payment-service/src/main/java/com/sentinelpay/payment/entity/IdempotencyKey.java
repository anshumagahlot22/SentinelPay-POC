package com.sentinelpay.payment.entity;

import com.sentinelpay.payment.enums.IdempotencyStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Transient;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import org.springframework.data.domain.Persistable;

import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Guard row for one {@code Idempotency-Key}. The primary key on {@code idempotency_key} is what
 * guarantees exactly-once processing: when concurrent requests insert the same key,
 * PostgreSQL lets exactly one insert succeed.
 */
@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey implements Persistable<UUID> {

    /**
     * The id is assigned in code, so Spring Data cannot tell a new row from an existing one and
     * would call {@code merge} (SELECT, then INSERT or UPDATE). Forcing {@code persist} means a
     * duplicate id always fails with a unique-constraint violation instead of silently
     * overwriting the existing row.
     */
    @Transient
    private boolean isNew = true;

    @Id
    @Column(name = "idempotency_key", columnDefinition = "UUID")
    private UUID idempotencyKey;

    @Column(name = "payment_id", nullable = false, columnDefinition = "UUID")
    private UUID paymentId;

    /** SHA-256 (hex) of the canonical request payload; detects "same key, different payload". */
    @Column(nullable = false, length = 64)
    private String payloadHash;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private IdempotencyStatus status;

    private Instant createdAt;
    private Instant updatedAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "created_by", columnDefinition = "UUID")
    private UUID createdBy;

    @Column(name = "updated_by", columnDefinition = "UUID")
    private UUID updatedBy;

    protected IdempotencyKey() {
        // JPA requires no-arg constructor
    }

    /**
     * Creates a freshly claimed key in {@link IdempotencyStatus#PENDING} state.
     *
     * @param ttl how long the key is remembered; a retry after expiry is treated as a new request
     */
    public IdempotencyKey(UUID idempotencyKey, UUID paymentId, String payloadHash, Duration ttl) {
        this(idempotencyKey, paymentId, payloadHash, ttl, Instant.now());
    }

    /**
     * Same as above, with the claim time given by the caller. The service passes its own
     * {@link java.time.Clock}, so the expiry is measured on the same clock that later checks it.
     */
    public IdempotencyKey(UUID idempotencyKey, UUID paymentId, String payloadHash, Duration ttl, Instant now) {
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        this.paymentId = Objects.requireNonNull(paymentId, "paymentId");
        this.payloadHash = Objects.requireNonNull(payloadHash, "payloadHash");
        this.status = IdempotencyStatus.PENDING;
        Objects.requireNonNull(now, "now");
        this.createdAt = now;
        this.updatedAt = now;
        this.expiresAt = now.plus(Objects.requireNonNull(ttl, "ttl"));
    }

    /** The payment reached a final result; retries now get the stored result back. */
    public void markCompleted() {
        this.status = IdempotencyStatus.COMPLETED;
    }

    /** Processing never finished (e.g. crash mid-flight); set by the stale-key cleanup job. */
    public void markFailed() {
        this.status = IdempotencyStatus.FAILED;
    }

    /** True if a retry with the same payload is for the same request (hashes are hex, case-insensitive). */
    public boolean matchesPayload(String otherPayloadHash) {
        return payloadHash.equalsIgnoreCase(otherPayloadHash);
    }

    public boolean isExpired(Instant now) {
        return !now.isBefore(expiresAt);
    }

    @Override
    public UUID getId() {
        return idempotencyKey;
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

    public UUID getIdempotencyKey() { return idempotencyKey; }
    public UUID getPaymentId() { return paymentId; }
    public String getPayloadHash() { return payloadHash; }
    public IdempotencyStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public UUID getCreatedBy() { return createdBy; }
    public UUID getUpdatedBy() { return updatedBy; }

    @PrePersist
    protected void onCreate() {
        // createdAt/expiresAt are set in the constructor so the TTL is measured from the same instant
        this.createdBy = resolveCurrentUserId();
        this.updatedBy = this.createdBy;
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
            // principal is not a UUID (e.g. anonymous) — audit column stays null
        }
        return null;
    }
}
