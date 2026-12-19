# ADR 0003: Kafka partitioning and ordering strategy

**Status:** Accepted · **Date:** 2026-12-18

## Context

payment-service publishes `PaymentEvent`s (CAPTURED, DECLINED, FAILED, REFUNDED) to `payment-events`; ledger-service turns them into ledger rows. For one payment the order matters: a REFUND should not be applied before the CHARGE it refunds. Across payments it does not matter, and we want parallelism. Kafka only guarantees order inside a partition, and it delivers at least once.

## Decision

- **Message key = paymentId.** Kafka hashes the key to a partition, so every event of one payment lands on the same partition and is read in the order it was written. Different payments spread across partitions.
- **3 partitions, 3 consumer threads** in the `ledger-service` group (`concurrency: 3`). One partition is read by one thread at a time, which keeps per-payment order while three payments are processed in parallel. More ledger instances share the partitions through the consumer group.
- **Producer:** `acks=all` and `enable.idempotence=true`, so an acknowledged event is durable and producer retries never write it twice into the partition. The outbox relay sends rows in id order and stops a batch at the first failure, so a later event of a payment cannot overtake an earlier one (ADR 0004).
- **Consumer: at-least-once delivery, idempotent processing.** Offsets are committed per record after the database transaction (`ack-mode: record`, auto-commit off). The ledger writes with `INSERT ... ON CONFLICT (event_id) DO NOTHING` against a unique `event_id`, so a redelivered event inserts nothing. Exactly-once effect without Kafka transactions.
- **Poison messages:** `DefaultErrorHandler` retries 3 times, 1s apart, then `DeadLetterPublishingRecoverer` sends the record to `payment-events.DLT`. Validation errors (`InvalidPaymentEventException`: bad JSON, amount, currency) skip the retries. The partition is never blocked by one bad record.
- **Headers:** `X-Correlation-Id`, `eventId` and `eventType`, so a request is traceable gateway → payment → Kafka → ledger in the logs.

## Consequences

- Per-payment ordering holds as long as a payment's events come from one publisher in id order, which the outbox relay guarantees. Changing the partition count later re-maps keys; events already in flight for a payment could then be read out of order during the switch, so the count is fixed at creation.
- Three partitions cap ledger parallelism at three threads. Enough for the POC; raise it when creating the topic in a real deployment.
- Duplicates are expected and harmless: demo 9 re-publishes an event twice and the ledger keeps one row.
- A DLT record needs a person: it is logged, and replaying it is manual in the POC.

## Alternatives considered

- **Key = userId or merchantId:** orders all of a merchant's payments, which we do not need, and creates hot partitions for big merchants.
- **No key (round robin):** best spread, but a refund could be processed before its charge.
- **Kafka transactions / exactly-once semantics end to end:** needs the consumer's database write inside a Kafka transaction, which it cannot be (PostgreSQL is outside Kafka). The unique `event_id` gives the same effect more simply.
