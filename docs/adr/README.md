# Architecture Decision Records

| # | Decision | Status |
|---|----------|--------|
| [0001](0001-idempotency-key-storage-and-races.md) | Idempotency keys in PostgreSQL, claimed with an insert-only unique row | Accepted |
| [0002](0002-circuit-breaker-and-behaviour-when-open.md) | Resilience4j around the bank call; an open circuit rejects the payment (FAILED + 503) | Accepted |
| [0003](0003-kafka-partitioning-and-ordering.md) | `payment-events` keyed by paymentId, 3 partitions, idempotent consumer | Accepted |
| [0004](0004-transactional-outbox.md) | Transactional outbox with a polling relay instead of publishing inside the request | Accepted |

Format: context, decision, consequences, alternatives considered.
