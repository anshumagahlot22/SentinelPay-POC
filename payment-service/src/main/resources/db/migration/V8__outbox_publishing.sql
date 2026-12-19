-- ============================================================================
-- SentinelPay Payment Service — V8: Outbox publishing metadata
-- ============================================================================
--  - aggregate_id: the paymentId, used as the Kafka message key so every event of one
--    payment lands on the same partition and is consumed in order
--  - published_at: when the publisher got Kafka's acknowledgement for the row
--  - publish_attempts: failed sends so far (a growing number means Kafka is unreachable)

ALTER TABLE outbox ADD COLUMN aggregate_id UUID;
ALTER TABLE outbox ADD COLUMN published_at TIMESTAMPTZ;
ALTER TABLE outbox ADD COLUMN publish_attempts INTEGER NOT NULL DEFAULT 0;

-- Rows written before this migration carry the paymentId inside the JSON payload.
UPDATE outbox SET aggregate_id = (payload ->> 'paymentId')::uuid WHERE aggregate_id IS NULL;

ALTER TABLE outbox ALTER COLUMN aggregate_id SET NOT NULL;

-- The publisher reads unprocessed rows in insertion order.
DROP INDEX IF EXISTS idx_outbox_processed;
CREATE INDEX idx_outbox_unprocessed_id ON outbox (id) WHERE processed = FALSE;
