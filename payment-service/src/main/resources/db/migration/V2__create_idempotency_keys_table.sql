-- ============================================================================
-- SentinelPay Payment Service — V2: Idempotency Keys Guard Table
-- ============================================================================
-- Design Principles Applied:
--  - Prevents double-charge under client retries / Kafka redelivery
--  - Same key + same payload → return original result (no re-charge)
--  - Same key + different payload → 409 Conflict
--  - Concurrent same key → exactly one charge (DB-level locking in app code)
--  - FK to payments exists (same database) to keep referential integrity
--  - UUID PK & TIMESTAMPTZ per CLAUDE.md standards
--  - Audit columns: created_by / updated_by track key lifecycle

CREATE TABLE idempotency_keys (
    idempotency_key UUID PRIMARY KEY,
    payment_id UUID NOT NULL,
    payload_hash VARCHAR(64) NOT NULL,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    created_by UUID,
    updated_by UUID
);

-- Index: fast lookup by idempotency header on every incoming POST /payments
CREATE INDEX idx_idempotency_keys_key ON idempotency_keys (idempotency_key);

-- Index: fast reverse lookup when resolving which key owns a payment
CREATE INDEX idx_idempotency_keys_payment_id ON idempotency_keys (payment_id);

-- FK constraint within same database
ALTER TABLE idempotency_keys
    ADD CONSTRAINT fk_idempotency_keys_payments
    FOREIGN KEY (payment_id) REFERENCES payments (payment_id);
