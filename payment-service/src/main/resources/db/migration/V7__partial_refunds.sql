-- ============================================================================
-- SentinelPay Payment Service — V7: Partial Refunds
-- ============================================================================
-- Design Principles Applied:
--  - Spec allows partial refunds, so the payment needs to know how much was already given back.
--    refunded_amount is a running total; the service rejects a refund that would push it past amount.
--  - Each refund is its own row in `refunds` (who, how much, why) — an audit trail and the source
--    of one PAYMENT_REFUNDED event per refund.
--  - New status PARTIALLY_REFUNDED sits between CAPTURED and REFUNDED.
--  - CHECK constraints make an over-refund impossible even if application code had a bug.

ALTER TABLE payments
    ADD COLUMN refunded_amount NUMERIC(19,4) NOT NULL DEFAULT 0;

ALTER TABLE payments
    ADD CONSTRAINT chk_payments_refunded_amount
    CHECK (refunded_amount >= 0 AND refunded_amount <= amount);

CREATE TABLE refunds (
    refund_id UUID PRIMARY KEY,
    payment_id UUID NOT NULL REFERENCES payments (payment_id),
    amount NUMERIC(19,4) NOT NULL CHECK (amount > 0),
    currency VARCHAR(3) NOT NULL,
    reason VARCHAR(255) NOT NULL,
    correlation_id VARCHAR(36),
    created_at TIMESTAMPTZ NOT NULL,
    created_by UUID
);

CREATE INDEX idx_refunds_payment_id ON refunds (payment_id);
