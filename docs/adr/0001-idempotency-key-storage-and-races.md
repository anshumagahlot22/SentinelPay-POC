# ADR 0001: Idempotency key storage and race-condition strategy

**Status:** Accepted · **Date:** 2026-12-17

## Context

`POST /api/v1/payments` must never charge twice, whatever the client does: retry after a timeout, double-click, or fire the same request from several threads at once. The spec asks for an `Idempotency-Key` header (UUID) with three outcomes:

- same key, same payload → the original result, no new charge
- same key, different payload → 409 Conflict
- concurrent requests with one key → exactly one charge

Read-then-write ("look up the key, and if it is missing, charge") has a race: two requests both see "missing" and both charge. Whatever we choose has to make the database, not the application, decide the winner.

## Decision

1. **Storage: PostgreSQL table `idempotency_keys`** in the payment database, primary key `idempotency_key UUID`. Columns: `payment_id` (FK), `payload_hash`, `status` (`PENDING | COMPLETED | FAILED`), `created_at`, `expires_at`.
2. **Claim with one insert, inside one transaction.** The service inserts the `payments` row (status CREATED) and the key row together and commits. The primary key makes the second insert of the same key fail with a unique violation. **The bank is called only after this commit**, so only the request that won the insert ever reaches the bank.
3. **The loser replays.** On `DataIntegrityViolationException` the service reads the winner's key row and:
   - payload hash differs → 409 `IDEMPOTENCY_KEY_CONFLICT`
   - status `PENDING` (the winner is still talking to the bank) → 409 `IDEMPOTENCY_REQUEST_IN_PROGRESS` with `Retry-After: 1`
   - otherwise → the stored payment (200), or the same 503 if it had FAILED
4. **Payload fingerprint:** SHA-256 over a canonical string of userId, merchantOrderId, amount (`stripTrailingZeros`, so `50.0` equals `50.00`), currency, card token, last4, brand and description. Including the userId means another user replaying someone's key gets a conflict, never their payment.
5. **Lifecycle and TTL:** the key turns `COMPLETED` in the same transaction that records the bank result and writes the outbox event. Keys live 24 hours (`expires_at`); a scheduled job deletes expired ones and marks keys still `PENDING` after 5 minutes (a crash mid-request) as `FAILED`, failing their CREATED payment so nothing stays stuck.

## Consequences

- Exactly-once charging rests on a unique index, which PostgreSQL guarantees across threads, connections and service instances. No distributed lock, no Redis dependency in the money path.
- Proven by `PaymentIdempotencyIntegrationTest`: 20 threads, one key → one bank charge, one payment row, one outbox event (real PostgreSQL via Testcontainers), and by demo scripts 4–6 on the full stack.
- Concurrent losers get a fast 409 "in progress" instead of waiting on a lock; the client retries after a second and gets the final answer.
- A key is remembered for 24 hours. A retry after that is treated as a new payment. That window is a product decision, set in `payment.idempotency.ttl`.
- If the service dies after the bank charged but before recording it, the cleanup job marks the payment FAILED. Reconciling with the bank by paymentId is out of scope for the POC; the mock bank's idempotency per paymentId keeps a retry from charging twice.

## Alternatives considered

- **`SELECT ... FOR UPDATE` on the key row:** needs the row to exist first, so it does not solve the first-insert race by itself, and it holds a row lock during a slow bank call.
- **Redis `SETNX`:** fast, but a second store must agree with PostgreSQL; if Redis loses the key (eviction, failover) a duplicate charge is possible. Postgres keeps the key and the payment in one transaction.
- **Unique constraint on `merchant_order_id`:** ties idempotency to a business field the client may reuse legitimately, and gives no way to tell a retry from a conflicting request.
