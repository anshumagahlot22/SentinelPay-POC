-- ============================================================================
-- SentinelPay Payment Service — V5: Payment Failure Reason
-- ============================================================================
-- Design Principles Applied:
--  - Backs PaymentResponse.failureReason (null unless status is DECLINED or FAILED)
--  - Stores a human-readable reason only — never card data
--  - Nullable: successful payments have no failure reason

ALTER TABLE payments
    ADD COLUMN failure_reason VARCHAR(255);
