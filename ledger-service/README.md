# ledger-service

Consumes `payment-events` from Kafka and keeps an **append-only ledger** of money that moved. Port **8083**, database `sentinelpay_ledger`.

## What gets recorded

| Event | Ledger entry |
|-------|--------------|
| `PAYMENT_CAPTURED` | `CHARGE`, positive amount |
| `PAYMENT_REFUNDED` | `REFUND`, negative amount (the refunded part) |
| `PAYMENT_DECLINED`, `PAYMENT_FAILED` | nothing: no money moved |

Summing a payment's entries gives what the merchant kept (a fully refunded payment sums to 0).

## Schema (Flyway)

- `V1__create_ledger_entries.sql`: `ledger_entries` (entry_id UUID PK, **event_id UNIQUE**, payment_id, user_id, merchant_order_id, entry_type, amount `NUMERIC(19,4)`, currency, correlation_id, occurred_at, recorded_at). CHECK constraints: entry_type is CHARGE/REFUND, charges are > 0 and refunds < 0. Index on (payment_id, recorded_at).
- `V2__ledger_append_only_guard.sql`: trigger that rejects UPDATE and DELETE on `ledger_entries`.

## Consumer idempotency

Kafka delivers **at least once**: after a crash or a rebalance the same event can arrive again. The consumer turns that into an **exactly-once effect**:

1. The listener parses the record and calls `LedgerService.record(event)` in one DB transaction.
2. The row is written with `INSERT ... ON CONFLICT (event_id) DO NOTHING`. A duplicate inserts 0 rows and is logged as `DUPLICATE`. This is atomic, so two consumers racing on the same event cannot both insert.
3. The offset is committed only after the record is processed (`ack-mode: record`, auto-commit off).

## Append-only, three layers

1. `LedgerEntry` is `@Immutable` with no setters.
2. `LedgerEntryRepository` extends the bare `Repository` interface, so there is no `save`, `delete` or `deleteAll` to call. The only write is `insertIfAbsent`.
3. The database trigger refuses UPDATE/DELETE, even from psql.

## Errors and the dead-letter topic

- `InvalidPaymentEventException` (unreadable JSON, missing fields, amount ≤ 0, no currency) is a **poison message**: it goes straight to `payment-events.DLT`, with the original key, value and headers plus exception headers.
- Any other failure (for example the database is down) is retried `ledger.kafka.max-retries` times (default 3) with `retry-interval` (1s) between tries, then goes to the DLT.
- Either way the consumer moves on, so one bad record never blocks its partition.

## Correlation ID

The `X-Correlation-Id` Kafka header (or the event's `correlationId` field) is put into the MDC while the record is processed, so every log line about it carries the ID, and it is stored on the ledger row.

## Read API

`GET /api/v1/ledger/entries?paymentId=...` (ADMIN only; `page`/`size` when listing all entries, size 1–100)

```json
{ "content": [ { "entryId": "…", "paymentId": "…", "entryType": "CHARGE", "amount": 80.0000, "currency": "USD", "recordedAt": "2026-12-18T10:00:00Z" } ],
  "page": 0, "size": 1, "totalElements": 1, "totalPages": 1 }
```

The JWT is checked here too (defense in depth): 401 `AUTHENTICATION_REQUIRED` without a valid token, 403 `ACCESS_DENIED` for ROLE_USER.

## Config

| Variable | Default | Meaning |
|----------|---------|---------|
| `DB_HOST` / `DB_PORT` / `DB_NAME` / `DB_USERNAME` | localhost / 5432 / sentinelpay_ledger / sentinelpay | Postgres |
| `DB_PASSWORD` | none (required) | Postgres password |
| `JWT_SECRET` | none (required) | Same HS256 secret as auth-service |
| `KAFKA_BOOTSTRAP_SERVERS` | localhost:9092 | Kafka |

## Tests

- `LedgerServiceTest` (unit): event type → entry type and sign, duplicate, ignored events, poison checks.
- `LedgerIntegrationTest` (Testcontainers Postgres + Kafka): one entry per event with its correlation ID, the same event published 3 times gives 1 row, refunds sum to zero, declines write nothing, a poison message lands on the DLT and the next event still gets through, UPDATE/DELETE are refused, and the read API's 401/403/200 matrix.
