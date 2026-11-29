-- ============================================================================
-- SentinelPay Payment Service — V1: Core Payments Table
-- ============================================================================
-- Design Principles Applied:
--  - UUID primary keys (prevents enumeration attacks, per CLAUDE.md)
--  - TIMESTAMPTZ for all timestamps (timezone-aware)
--  - NUMERIC(19,4) for monetary amount (BigDecimal-safe, no floating point)
--  - Optimistic locking via @Version (integer version column)
--  - Status stored as VARCHAR (mapped to PaymentStatus enum as STRING)
--  - Card data: only tokenized reference + masked display (never raw PAN)
--  - Audit columns: created_by / updated_by track who created or last modified
--  - No FK constraint on user_id → auth DB (cross-database FK not enforced in PG)

CREATE TABLE payments (
    payment_id UUID PRIMARY KEY,
    user_id UUID NOT NULL,
    amount NUMERIC(19,4) NOT NULL,
    currency VARCHAR(3) NOT NULL DEFAULT 'USD',
    status VARCHAR(20) NOT NULL,
    card_token VARCHAR(64) NOT NULL,
    masked_card VARCHAR(20) NOT NULL,
    correlation_id VARCHAR(36),
    version INTEGER NOT NULL DEFAULT 1,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    created_by UUID,
    updated_by UUID
);

-- Query indexes for common lookups
CREATE INDEX idx_payments_user_id ON payments (user_id);
CREATE INDEX idx_payments_status ON payments (status);
CREATE INDEX idx_payments_created_at ON payments (created_at);
