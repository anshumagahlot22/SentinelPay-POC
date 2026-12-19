# ADR 0004: Transactional outbox for publishing payment events

**Status:** Accepted · **Date:** 2026-12-19

## Context

When a payment changes state, two things must happen: the database row changes and an event goes to Kafka. They are two systems with no shared transaction. Publishing inside the request can lose events (commit succeeds, the service dies before `send`) or invent them (send succeeds, the commit rolls back). The spec's scenario 10 kills the service between commit and publish and expects the event to arrive after restart.

## Decision

- **Write the event to an `outbox` table in the same transaction as the payment change.** `OutboxEventWriter` runs with `Propagation.MANDATORY`, so it cannot be called outside that transaction. Either the status change and its event are both committed, or neither is.
- **A relay (`OutboxPublisher`) moves rows to Kafka.** Every 500ms it locks the oldest unpublished rows with `SELECT ... FOR UPDATE SKIP LOCKED`, sends each with key = paymentId (`aggregate_id` column), waits for Kafka's acknowledgement, and marks the row `processed` with `published_at`. The marks commit with the same transaction that holds the locks.
- **Failure handling:** a failed send increments `publish_attempts`, stops the batch (to keep per-payment order) and leaves the row for the next poll. `SKIP LOCKED` lets several service instances run the relay without sending the same row twice at the same time.

## Consequences

- No lost events: a committed payment always has its event row, and the row survives any crash until Kafka acknowledged it. Demo 10 stops Kafka, makes a payment, kills the service with `docker kill`, restarts everything, and the ledger entry appears.
- **At-least-once, not exactly-once:** if the service dies after Kafka acknowledged a row but before the commit marks it, the row is sent again on restart. The consumer is idempotent by `eventId` (ADR 0003), so the duplicate is dropped.
- Events reach Kafka up to one poll interval after the commit (about half a second). Acceptable for ledger updates.
- Published rows stay in the table. A retention job (delete processed rows older than N days) is a follow-up.
- Tested in `OutboxPublisherTest` (batch stops at the first failure, keys and headers) and `OutboxKafkaIntegrationTest` (real PostgreSQL and Kafka, including a row committed while no publisher ran).

## Alternatives considered

- **Publish after commit (`@TransactionalEventListener(AFTER_COMMIT)`):** simple, but a crash between commit and send loses the event, which is exactly scenario 10.
- **Change data capture (Debezium reading the PostgreSQL WAL):** no polling and lower latency, but another moving part (Kafka Connect) to run and explain. The polling relay is enough at POC volume.
- **Kafka transactions:** cannot include the PostgreSQL write.
