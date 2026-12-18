-- ============================================================================
-- ledger_entries: append-only record of money that moved.
--   CHARGE  -> amount > 0 (a captured payment)
--   REFUND  -> amount < 0 (money returned to the customer)
-- event_id is UNIQUE: it is the Kafka consumer's dedupe key, so a redelivered
-- event can never create a second row.
-- ============================================================================
CREATE TABLE ledger_entries (
    entry_id           UUID           PRIMARY KEY,
    event_id           UUID           NOT NULL,
    payment_id         UUID           NOT NULL,
    user_id            VARCHAR(64),
    merchant_order_id  VARCHAR(100),
    entry_type         VARCHAR(20)    NOT NULL,
    amount             NUMERIC(19, 4) NOT NULL,
    currency           VARCHAR(3)     NOT NULL,
    correlation_id     VARCHAR(100),
    occurred_at        TIMESTAMPTZ    NOT NULL,
    recorded_at        TIMESTAMPTZ    NOT NULL DEFAULT now(),

    CONSTRAINT uq_ledger_entries_event_id UNIQUE (event_id),
    CONSTRAINT chk_ledger_entries_type CHECK (entry_type IN ('CHARGE', 'REFUND')),
    CONSTRAINT chk_ledger_entries_amount_sign CHECK (
        (entry_type = 'CHARGE' AND amount > 0) OR (entry_type = 'REFUND' AND amount < 0)
    )
);

CREATE INDEX idx_ledger_entries_payment_id ON ledger_entries (payment_id, recorded_at);
