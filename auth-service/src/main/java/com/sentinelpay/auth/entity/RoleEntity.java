package com.sentinelpay.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import jakarta.persistence.EntityListeners;
import java.time.Instant;
import java.util.UUID;

/**
 * JPA entity mapping to the {@code roles} table.
 * <p>
 * This is a <strong>reference/lookup entity</strong> — read-mostly.
 * Roles are seeded by Flyway migration V2, rarely created at runtime.
 * </p>
 * <p>
 * The relationship is <strong>unidirectional</strong> — there is no
 * {@code @ManyToMany} back-reference to users. We never need to navigate
 * from role → users in this service; keeping it unidirectional avoids
 * unnecessary complexity.
 * </p>
 */
@Entity
@Table(name = "roles")
@EntityListeners(AuditingEntityListener.class)
public class RoleEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(nullable = false, length = 50, unique = true)
    private String name;

    @Column(length = 255)
    private String description;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    // --- Constructors ---

    protected RoleEntity() {
        // JPA requires a no-arg constructor
    }

    public RoleEntity(String name, String description) {
        this.name = name;
        this.description = description;
    }

    // --- Getters ---

    public UUID getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    // --- equals / hashCode on name (natural key) ---

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        RoleEntity that = (RoleEntity) o;
        return name != null && name.equals(that.name);
    }

    @Override
    public int hashCode() {
        return name != null ? name.hashCode() : 0;
    }

    @Override
    public String toString() {
        return "RoleEntity{name='" + name + "'}";
    }
}
