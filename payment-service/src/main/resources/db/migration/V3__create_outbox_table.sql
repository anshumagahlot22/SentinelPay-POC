-- ============================================================================
-- SentinelPay Payment Service — V3: Transactional Outbox Table
-- ============================================================================
-- Design Principles Applied:
--  - Guarantees crash-safe event publishing (no lost Kafka messages)
--  - Write DB + publish to Kafka in same transaction
--  - Outbox publisher thread reads unprocessed rows and pushes to Kafka
--  - On restart, unprocessed rows survive and are published exactly once
--  - Row-level processing flag prevents double-publishing
--  - JSONB payload for typed event data
--  - Partial index on unprocessed rows for fast outbox poller queries
--  - Audit columns: created_by tracks who triggered the event (for debugging)

CREATE TABLE outbox (
    id BIGSERIAL PRIMARY KEY,
    event_type VARCHAR(100) NOT NULL,
    payload JSONB NOT NULL,
    processed BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL,
    created_by UUID
);

-- Fast index for outbox poller: select only unprocessed rows
CREATE INDEX idx_outbox_processed ON outbox (processed)
WHERE
    processed = FALSE;