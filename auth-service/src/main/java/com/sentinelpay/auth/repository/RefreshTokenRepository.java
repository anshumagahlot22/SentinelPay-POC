package com.sentinelpay.auth.repository;

import com.sentinelpay.auth.entity.RefreshTokenEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for {@link RefreshTokenEntity}.
 * <p>
 * Includes bulk operations for reuse detection (revoke-all) and
 * scheduled cleanup of expired tokens.
 * </p>
 */
@Repository
public interface RefreshTokenRepository extends JpaRepository<RefreshTokenEntity, UUID> {

    /**
     * Find a refresh token by its SHA-256 hash.
     */
    Optional<RefreshTokenEntity> findByTokenHash(String tokenHash);

    /**
     * Revoke all active (non-revoked) refresh tokens for a given user.
     * Used when token reuse is detected — nuclear option to protect the account.
     * <p>
     * Bulk update (single SQL statement) instead of load-all + set + save-each
     * for atomicity and performance.
     * </p>
     *
     * @return the number of tokens revoked
     */
    @Modifying
    @Query("UPDATE RefreshTokenEntity r SET r.revoked = true WHERE r.user.id = :userId AND r.revoked = false")
    int revokeAllByUserId(@Param("userId") UUID userId);

    /**
     * Delete all expired tokens (for scheduled cleanup).
     * Prevents the refresh_tokens table from growing unbounded.
     *
     * @return the number of tokens deleted
     */
    @Modifying
    @Query("DELETE FROM RefreshTokenEntity r WHERE r.expiresAt < :now")
    int deleteExpiredTokens(@Param("now") Instant now);
}
