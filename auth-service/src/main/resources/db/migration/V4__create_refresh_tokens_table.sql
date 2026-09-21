-- ============================================================================
-- V4: Refresh Tokens table
-- ============================================================================
-- Stores SHA-256 hashes of refresh tokens, NEVER the plaintext token.
-- If the DB is breached, attackers get hashes — not usable tokens.
-- SHA-256 is fine here (vs BCrypt for passwords) because refresh tokens
-- have high entropy (64 random bytes) and can't be brute-forced.

CREATE TABLE refresh_tokens (
    id          UUID         PRIMARY KEY DEFAULT gen_random_uuid(),
    user_id     UUID         NOT NULL REFERENCES users(id) ON DELETE CASCADE,
    token_hash  VARCHAR(512) NOT NULL,
    expires_at  TIMESTAMPTZ  NOT NULL,
    revoked     BOOLEAN      NOT NULL DEFAULT FALSE,
    device_info VARCHAR(50),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT NOW(),

    CONSTRAINT uk_refresh_tokens_hash UNIQUE (token_hash)
);

-- Index for "find all tokens for user" (logout-all, reuse detection revoke-all)
CREATE INDEX idx_refresh_tokens_user_id ON refresh_tokens(user_id);

-- Index for scheduled cleanup of expired tokens
CREATE INDEX idx_refresh_tokens_expires ON refresh_tokens(expires_at);
