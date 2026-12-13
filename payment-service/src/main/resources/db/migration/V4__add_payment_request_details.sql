-- ============================================================================
-- SentinelPay Payment Service — V4: Payment Request Details
-- ============================================================================
-- Design Principles Applied:
--  - Aligns the payments table with PaymentRequest DTO fields
--  - merchant_order_id: caller's order reference (used for reconciliation / lookups)
--  - description: optional free-text note from the caller (max 255 per DTO)
--  - brand: display-only card brand (e.g. VISA) alongside masked_card — never raw PAN
--  - All columns nullable to stay backward compatible with any existing rows

ALTER TABLE payments
    ADD COLUMN merchant_order_id VARCHAR(64),
    ADD COLUMN description VARCHAR(255),
    ADD COLUMN brand VARCHAR(20);

-- Fast lookup by caller order reference (common reconciliation query)
CREATE INDEX idx_payments_merchant_order_id ON payments (merchant_order_id);