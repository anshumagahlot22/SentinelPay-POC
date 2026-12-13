package com.sentinelpay.auth.scheduler;

import com.sentinelpay.auth.repository.RefreshTokenRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

/**
 * Background scheduled job that periodically deletes expired refresh tokens from the database.
 */
@Component
public class TokenCleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(TokenCleanupScheduler.class);

    private final RefreshTokenRepository refreshTokenRepository;

    public TokenCleanupScheduler(RefreshTokenRepository refreshTokenRepository) {
        this.refreshTokenRepository = refreshTokenRepository;
    }

    /**
     * Purges expired refresh tokens based on the configured cron schedule.
     */
    @Scheduled(cron = "${auth.token-cleanup.cron:0 0 3 * * ?}")
    @Transactional
    public void cleanupExpiredTokens() {
        log.info("Starting scheduled cleanup of expired refresh tokens...");
        Instant now = Instant.now();
        int deletedCount = refreshTokenRepository.deleteExpiredTokens(now);
        log.info("Completed scheduled cleanup: deleted {} expired refresh token(s)", deletedCount);
    }
}
