# SentinelPay — Payment Service (`payment-service`)

The core of SentinelPay. It accepts payment requests, enforces idempotency so a customer is never charged twice, calls the (mock) bank, records the result, and writes a payment event to a transactional outbox in the same database transaction.

> **Status: ✅ Implemented.** Endpoints, idempotency (including a 20-thread race test on real PostgreSQL), the bank client wrapped with Resilience4j, partial refunds, the transactional outbox with its Kafka relay, idempotency-key cleanup and JSON logs are built and tested. See [§8 Implementation Progress](#8-implementation-progress).

---

## 1. Overview

| Item | Value |
|---|---|
| Port | `8082` |
| Database | PostgreSQL `sentinelpay_payment` |
| Schema management | Flyway (`ddl-auto: validate`; Hibernate only checks the schema) |
| Auth | Stateless HS256 JWT issued by `auth-service`, validated locally (defense in depth) |
| Bank | `mock-bank-service` at `BANK_BASE_URL` (default `http://localhost:8085`) |
| Base package | `com.sentinelpay.payment` |

---

## 2. API

All endpoints need `Authorization: Bearer <access token>` from `auth-service`.

| Method & path | Role | Notes |
|---|---|---|
| `POST /api/v1/payments` | `USER` | Header `Idempotency-Key: <uuid>` required. **201** + `Location` on the first call, **200** with the same body on a replay |
| `GET /api/v1/payments/{id}` | owner or `ADMIN` | Anyone else gets 403 |
| `GET /api/v1/payments?page=0&size=20` | `USER` | Own payments (all payments for an admin), newest first. `size` is capped at 100 |
| `POST /api/v1/payments/{id}/refunds` | `ADMIN` | Body `{"amount": 25.00, "reason": "damaged"}`. Partial refunds allowed |
| `GET /actuator/health` | public | |

```bash
curl -X POST http://localhost:8082/api/v1/payments \
  -H "Authorization: Bearer $TOKEN" \
  -H "Idempotency-Key: 6f1c2e5a-3b7d-4c2e-9a10-0d9b3f6e8a21" \
  -H "Content-Type: application/json" \
  -d '{"merchantOrderId":"ORD-1001","amount":249.99,"currency":"USD",
       "paymentMethod":{"type":"CARD","cardToken":"tok_4f9a1c2e7b","last4":"4242","brand":"VISA"},
       "description":"Order #1001"}'
```

What the client sees:

| Situation | Response |
|---|---|
| Bank approves | 201, `status: CAPTURED` |
| Bank declines | 201, `status: DECLINED`, `failureReason`. A decline is a result, not an error, and is never retried |
| Bank down / unreachable | 503 `PAYMENT_GATEWAY_UNAVAILABLE`. The payment is stored as FAILED, no money moved. Retry with a **new** key |
| Same key, same body again | 200, the stored payment. The bank is not called again |
| Same key, different body | 409 `IDEMPOTENCY_KEY_CONFLICT` |
| Same key while the first call is still running | 409 `IDEMPOTENCY_REQUEST_IN_PROGRESS` with `Retry-After: 1` |

---

## 3. Database Schema

| Migration | Table / change | Purpose |
|---|---|---|
| `V1__create_payments_table.sql` | `payments` | Payment record. `NUMERIC(19,4)` amount (BigDecimal), `card_token` + `masked_card` only (never a raw PAN), `version` column for optimistic locking |
| `V2__create_idempotency_keys_table.sql` | `idempotency_keys` | `idempotency_key` UUID primary key, `payload_hash` (SHA-256 of the request), `status`, FK to `payments` |
| `V3__create_outbox_table.sql` | `outbox` | Transactional outbox: `event_type`, JSONB `payload`, `processed` flag, partial index on unprocessed rows |
| `V4__add_payment_request_details.sql` | `payments` + 3 columns | `merchant_order_id` (indexed), `description`, `brand` |
| `V5__add_payment_failure_reason.sql` | `payments` + 1 column | `failure_reason`, set only when a payment is DECLINED or FAILED |
| `V6__idempotency_key_ttl_and_status.sql` | `idempotency_keys` | Adds `expires_at` (24h TTL, indexed); `status` limited to `PENDING / COMPLETED / FAILED` by a CHECK constraint |
| `V7__partial_refunds.sql` | `payments` + `refunds` | `payments.refunded_amount` with `CHECK (0 ≤ refunded_amount ≤ amount)`; new `refunds` table, one row per refund (amount, reason, admin, correlation ID) |
| `V8__outbox_publishing.sql` | `outbox` + 3 columns | `aggregate_id` (the paymentId, Kafka message key), `published_at`, `publish_attempts`; index on unprocessed rows by id |

All timestamps are `TIMESTAMPTZ`. All primary keys are UUIDs, except `outbox.id` (`BIGSERIAL`, used for ordering).

---

## 4. Payment State Machine

```
CREATED ──► AUTHORIZED ──► CAPTURED ──► PARTIALLY_REFUNDED ──► REFUNDED
  │  │           │             │                ▲  (more partial refunds)
  │  ▼           ▼             └────────────────┘
  │ DECLINED   FAILED          CAPTURED ──► REFUNDED (full refund in one go)
  ▼
FAILED
```

| From | Allowed next states | Why |
|---|---|---|
| `CREATED` | `AUTHORIZED`, `DECLINED`, `FAILED` | The bank approves, refuses (decline), or can't be reached |
| `AUTHORIZED` | `CAPTURED`, `FAILED` | Capture succeeds, or an infrastructure error happens before capture |
| `CAPTURED` | `PARTIALLY_REFUNDED`, `REFUNDED` | Admin refund of part or all of the amount |
| `PARTIALLY_REFUNDED` | `PARTIALLY_REFUNDED`, `REFUNDED` | Further refunds until the whole amount is returned |
| `DECLINED`, `FAILED`, `REFUNDED` | *none* | Terminal |

- The rules live in `PaymentStatus.canTransitionTo(...)`. `PaymentStatusTest` checks all 49 (from, to) pairs.
- The mock bank approves and captures in one call, so on approval the service runs `authorize()` then `capture()`.
- Every status change goes through one private method, `Payment.transitionTo(...)`. An illegal move throws `InvalidStateTransitionException` → **409 `INVALID_STATE_TRANSITION`**.
- `Payment.refund(amount)` adds to `refundedAmount`. Going past the captured amount throws `RefundAmountExceededException` → **422 `REFUND_AMOUNT_EXCEEDED`**. The database CHECK is a second guard.
- `Payment` has a `@Version` field, so two refunds racing each other cannot both succeed on stale data (the loser gets 409 `CONCURRENT_MODIFICATION`).

---

## 5. Idempotency (how "exactly one charge" works)

```
request ──► look up key ──► found & not expired? ──► replay (200 / 409 conflict / 409 in progress / 503)
                │
                └── not found ──► TX 1 "claim": INSERT payment (CREATED) + INSERT key (PENDING)
                                     │   primary key on idempotency_key: only one request can win
                                     │   loser: DataIntegrityViolationException → reload key → replay
                                     ▼
                                 bank call (outside any transaction, carries paymentId)
                                     ▼
                                 TX 2 "record": payment → CAPTURED / DECLINED / FAILED,
                                     key → COMPLETED, INSERT outbox event   (all or nothing)
```

- **Request fingerprint:** `RequestFingerprint.of(userId, request)` hashes a canonical string with SHA-256. Amounts are normalized (`50.0` and `50.00` match), and the userId is part of it, so one user's key never replays another user's payment.
- **Insert, never merge:** `IdempotencyKey` and `Refund` implement `Persistable<UUID>`. Without that, Spring Data treats an entity with an assigned id as existing and calls `merge()`, which could silently overwrite the winner's key.
- **Why the bank call is outside a transaction:** a database transaction should not stay open during a slow network call; that would hold a connection and row locks for seconds.
- **TTL and crash recovery:** `IdempotencyKeyCleanupJob` runs every 10 minutes. It deletes keys older than 24h, and fixes keys stuck in `PENDING` for over 5 minutes (the service died mid-flight): the payment becomes FAILED with a `PAYMENT_FAILED` event, or, if the payment had already finished, the key is marked COMPLETED.

| Key status | Meaning | A retry with the same key and body gets |
|---|---|---|
| `PENDING` | Key claimed; the bank call is in flight | 409 `IDEMPOTENCY_REQUEST_IN_PROGRESS` |
| `COMPLETED` | Payment reached a final result | The stored payment (no new charge) |
| `FAILED` | Bank unreachable, or processing crashed | 503 `PAYMENT_GATEWAY_UNAVAILABLE` again |

---

## 6. Code Layout

```
com.sentinelpay.payment
├── PaymentServiceApplication       (@EnableScheduling)
├── controller/   PaymentController
├── service/      PaymentService, PaymentResult, RequestFingerprint, OutboxEventWriter
├── bank/         BankClient, HttpBankClient, ResilientBankClient, BankChargeRequest, BankChargeResult,
│                 BankUnavailableException, BankTimeoutException
├── outbox/       OutboxPublisher (outbox table → Kafka payment-events)
├── scheduler/    IdempotencyKeyCleanupJob
├── config/       BankClientConfig (RestClient + Resilience4j wiring), KafkaTopicConfig, ClockConfig
├── entity/       Payment, Refund, IdempotencyKey, Outbox
├── enums/        PaymentStatus (state machine), IdempotencyStatus
├── repository/   PaymentRepository, RefundRepository, IdempotencyKeyRepository, OutboxRepository
├── dto/          PaymentRequest, PaymentResponse, RefundRequest, RefundResponse, PageResponse
├── exception/    GlobalExceptionHandler + domain exceptions
└── security/     SecurityConfig, JwtAuthenticationFilter, JwtTokenValidator, CorrelationIdFilter
```

- **`PaymentResponse`** never includes `cardToken`, `userId` or `version`. `PaymentRequest.PaymentMethod.toString()` and `BankChargeRequest.toString()` hide the card token so it can't reach a log line.
- **Outbox events** use the shared `PaymentEvent` record from `common-lib` (`eventId` for consumer dedupe, `paymentId` as the Kafka key, `correlationId` for tracing). `OutboxPublisher` polls every 500ms, locks rows with `FOR UPDATE SKIP LOCKED`, sends them in id order with `acks=all`, and marks each published after the ack; a failed send stops the batch so per-payment order holds ([ADR 0004](../docs/adr/0004-transactional-outbox.md)).
- **Resilience:** the only `BankClient` bean is `ResilientBankClient`: Retry (3 attempts, 5xx/connection errors only) → CircuitBreaker (50% of last 10, min 5, open 10s) → Bulkhead (10 concurrent) → TimeLimiter (3s). Declines and timeouts are never retried; an open circuit gives a fast 503 and a FAILED payment ([ADR 0002](../docs/adr/0002-circuit-breaker-and-behaviour-when-open.md)). Circuit state: `/actuator/circuitbreakers` (ADMIN) and `/actuator/health`.
- **Bank contract:** `POST {BANK_BASE_URL}/api/v1/bank/charges` with `{paymentId, merchantOrderId, amount, currency, cardToken}` → `{paymentId, approved, authorizationCode, declineReason}`. 5xx and connection errors become `BankUnavailableException`. The `X-Correlation-Id` header is forwarded.

### Error codes
Every error uses the shared `ApiError` body from `common-lib`, with the request's correlation ID.

| HTTP | `errorCode` |
|---|---|
| 400 | `VALIDATION_FAILED`, `MISSING_REQUIRED_HEADER`, `MALFORMED_REQUEST`, `INVALID_PARAMETER` |
| 401 | `AUTHENTICATION_REQUIRED` |
| 403 | `ACCESS_DENIED` |
| 404 | `PAYMENT_NOT_FOUND`, `NOT_FOUND` (unknown route) |
| 405 | `METHOD_NOT_ALLOWED` |
| 409 | `IDEMPOTENCY_KEY_CONFLICT`, `IDEMPOTENCY_REQUEST_IN_PROGRESS`, `INVALID_STATE_TRANSITION`, `CONCURRENT_MODIFICATION` |
| 422 | `REFUND_AMOUNT_EXCEEDED` |
| 503 | `PAYMENT_GATEWAY_UNAVAILABLE` |
| 500 | `INTERNAL_ERROR` |

---

## 7. Configuration & Environment Variables

| Variable / property | Default | Description |
|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | `localhost` / `5432` / `sentinelpay_payment` | PostgreSQL location |
| `DB_USERNAME` | `sentinelpay` | DB user |
| `DB_PASSWORD` | **none, required** | DB password |
| `JWT_SECRET` | **none, required** | Must equal `auth-service`'s secret (≥ 32 bytes) |
| `BANK_BASE_URL` | `http://localhost:8085` | Mock bank |
| `bank.connect-timeout` / `bank.read-timeout` | `2s` / `4s` | Socket limits; the 3s time limiter gives up first |
| `KAFKA_BOOTSTRAP_SERVERS` | `localhost:9092` | Kafka for the outbox relay |
| `OUTBOX_PUBLISHER_ENABLED` | `true` | Turn the relay off (some tests do) |
| `payment.outbox.poll-interval-ms` / `batch-size` | `500` / `50` | Relay pace |
| `resilience4j.*.instances.bank.*` | see `application.yml` | Circuit breaker, retry, bulkhead, time limiter |
| `payment.idempotency.ttl` | `24h` | How long a key replays |
| `payment.idempotency.stale-after` | `5m` | When a PENDING key counts as stuck |
| `payment.idempotency.cleanup-interval` | `PT10M` | Cleanup job schedule (ISO-8601: `@Scheduled` on Spring 6.1 does not read `10m`) |
| `payment.idempotency.cleanup-enabled` | `true` | Turned off in integration tests |

See [`.env.example`](../.env.example) in the repository root.

---

## 8. Implementation Progress

| # | Scope | Status |
|---|---|---|
| 1 | Flyway V1–V8, entities, repositories, state machine with partial refunds | ✅ Done |
| 2 | DTOs, `GlobalExceptionHandler`, domain exceptions | ✅ Done |
| 3 | JWT security (defense in depth) + correlation ID filter | ✅ Done |
| 4 | `PaymentController` + `PaymentService` with idempotency (sequential, conflict, concurrent race) | ✅ Done |
| 5 | HTTP bank client | ✅ Done |
| 6 | Admin refunds (partial and full) | ✅ Done |
| 7 | Idempotency key TTL cleanup and stuck-PENDING recovery | ✅ Done |
| 8 | Testcontainers integration tests, incl. the 20-thread same-key race | ✅ Done |
| 9 | Resilience4j (circuit breaker, 3s time limiter, retry, bulkhead) | ✅ Done |
| 10 | Outbox relay → Kafka `payment-events` (partition key `paymentId`) | ✅ Done |
| 11 | Dockerfile (root, shared), JSON structured logging | ✅ Done |

### Tests
| Test | Covers |
|---|---|
| `enums/PaymentStatusTest` | All 49 (from, to) transition pairs; only captured money is refundable |
| `entity/PaymentTest` | Transitions, partial and full refunds, over-refund rejected, no card-token leak |
| `entity/IdempotencyKeyTest` | Starts PENDING, 24h expiry boundary, payload-hash matching |
| `security/JwtTokenValidatorTest`, `security/SecurityConfigTest` | Token checks; 401/403 matrix |
| `bank/HttpBankClientTest` | Request body, correlation header, approve/decline, 5xx and 4xx handling (`MockRestServiceServer`) |
| `service/PaymentServiceTest` | Claim, replay, conflict, in-progress, decline, bank down, lost race, expired key, ownership, refunds |
| `controller/PaymentControllerTest` | `@WebMvcTest` with real security: status codes, roles, validation, error codes |
| `scheduler/IdempotencyKeyCleanupJobTest` | Stuck PENDING keys, already-finished payments, TTL delete |
| `integration/PaymentIdempotencyIntegrationTest` | **Real PostgreSQL** (Testcontainers): happy path + outbox row, sequential replay, payload conflict, **20 concurrent requests with one key → one bank charge, one payment, one outbox row**, refund cap |
| `bank/ResilientBankClientTest` | CLOSED → OPEN → HALF_OPEN → CLOSED, fast fail while open, no retry on decline, timeout or 4xx, bulkhead cap |
| `integration/BankResilienceIntegrationTest` | Real wiring over HTTP to a stub bank: open circuit → fast 503 and FAILED payments, 3s cut-off without retry, decline called once, admin-only actuator, health stays UP |
| `outbox/OutboxPublisherTest` | Key = paymentId, correlation header, batch stops at the first failed send |
| `integration/OutboxKafkaIntegrationTest` | **Real PostgreSQL + Kafka**: a payment's event reaches the topic keyed by paymentId with its correlation ID; a row committed while no publisher ran is delivered later |

Integration tests need Docker. `src/test/resources/docker-java.properties` pins `api.version=1.44`, because Docker Engine 29+ rejects the older API version Testcontainers asks for by default.

---

## 9. How to Run Locally

```bash
# 1. Start Postgres and Kafka with their ports published
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d postgres kafka

# 2. Build (installs common-lib) and run
export JWT_SECRET=...   DB_PASSWORD=...     # see .env.example
./mvnw clean install
./mvnw -pl payment-service spring-boot:run

# 3. Run only this module's tests (Docker must be running for the integration test)
./mvnw test -pl payment-service -am
```

Start `mock-bank-service` too, or `POST /api/v1/payments` returns 503 `PAYMENT_GATEWAY_UNAVAILABLE` (the designed behaviour when the bank can't be reached). For the full stack use `docker compose up --build` from the repository root.
