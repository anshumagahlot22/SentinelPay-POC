-- ============================================================================
-- SentinelPay Payment Service — V6: Idempotency Key TTL & Status Values
-- ============================================================================
-- Design Principles Applied:
--  - TTL strategy: every key expires 24h after creation (expires_at). A scheduled cleanup
--    job deletes expired keys; a retry after expiry is treated as a brand-new request.
--  - Status is now the IdempotencyStatus enum: PENDING | COMPLETED | FAILED
--    (old values CHARGED / CONFLICT are migrated), guarded by a CHECK constraint.
--  - Drops idx_idempotency_keys_key: the PRIMARY KEY already has a unique index on that column.

-- 1. TTL column (backfill any existing rows, then enforce NOT NULL)
ALTER TABLE idempotency_keys
    ADD COLUMN expires_at TIMESTAMPTZ;

UPDATE idempotency_keys
SET expires_at = created_at + INTERVAL '24 hours';

ALTER TABLE idempotency_keys
    ALTER COLUMN expires_at SET NOT NULL;

-- Cleanup job query: DELETE ... WHERE expires_at < now()
CREATE INDEX idx_idempotency_keys_expires_at ON idempotency_keys (expires_at);

-- 2. Status values aligned with IdempotencyStatus enum
UPDATE idempotency_keys SET status = 'COMPLETED' WHERE status = 'CHARGED';
UPDATE idempotency_keys SET status = 'FAILED'    WHERE status = 'CONFLICT';

ALTER TABLE idempotency_keys
    ADD CONSTRAINT chk_idempotency_keys_status
    CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED'));

-- 3. Redundant index (duplicates the primary key index)
DROP INDEX IF EXISTS idx_idempotency_keys_key;
