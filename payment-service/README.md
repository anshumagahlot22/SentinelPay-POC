# SentinelPay — Payment Service (`payment-service`)

The core of SentinelPay. It accepts payment requests, enforces idempotency so a customer is never charged twice, calls the (mock) bank through Resilience4j, and publishes payment events to Kafka through a transactional outbox.

> **Status: 🟡 In progress (foundations only).** The database schema, entities, state machine, DTOs, error handling and JWT security are in place and tested. **There are no payment endpoints yet:** no controller, no payment business logic, no idempotency enforcement, no bank client, no outbox publisher. See [§7 Implementation Progress](#7-implementation-progress).

---

## 1. Overview

| Item | Value |
|---|---|
| Port | `8082` |
| Database | PostgreSQL `sentinelpay_payment` |
| Schema management | Flyway (`ddl-auto: validate`; Hibernate only checks the schema) |
| Auth | Stateless HS256 JWT issued by `auth-service`, validated locally (defense in depth) |
| Base package | `com.sentinelpay.payment` |

---

## 2. Database Schema

| Migration | Table / change | Purpose |
|---|---|---|
| `V1__create_payments_table.sql` | `payments` | Payment record. `NUMERIC(19,4)` amount (BigDecimal), `card_token` + `masked_card` only (never a raw PAN), `version` column for optimistic locking |
| `V2__create_idempotency_keys_table.sql` | `idempotency_keys` | `idempotency_key` UUID primary key, `payload_hash` (SHA-256 of the request), `status`, FK to `payments` |
| `V3__create_outbox_table.sql` | `outbox` | Transactional outbox: `event_type`, JSONB `payload`, `processed` flag, partial index on unprocessed rows |
| `V4__add_payment_request_details.sql` | `payments` + 3 columns | `merchant_order_id` (indexed), `description`, `brand` |
| `V5__add_payment_failure_reason.sql` | `payments` + 1 column | `failure_reason`, set only when a payment is DECLINED or FAILED |
| `V6__idempotency_key_ttl_and_status.sql` | `idempotency_keys` | Adds `expires_at` (24h TTL, indexed); `status` limited to `PENDING / COMPLETED / FAILED` by a CHECK constraint; drops a redundant index |

All timestamps are `TIMESTAMPTZ`. All primary keys are UUIDs, except `outbox.id` (`BIGSERIAL`, used for ordering).

---

## 3. Payment State Machine

```
CREATED ──► AUTHORIZED ──► CAPTURED ──► REFUNDED
  │  │           │
  │  ▼           ▼
  │ DECLINED   FAILED
  ▼
FAILED
```

| From | Allowed next states | Why |
|---|---|---|
| `CREATED` | `AUTHORIZED`, `DECLINED`, `FAILED` | The bank either approves, refuses (decline), or can't be reached (timeout, circuit open, 5xx) |
| `AUTHORIZED` | `CAPTURED`, `FAILED` | Capture succeeds, or an infrastructure error happens before capture |
| `CAPTURED` | `REFUNDED` | Admin refund |
| `DECLINED`, `FAILED`, `REFUNDED` | *none* | Terminal |

- The rules live in `PaymentStatus.canTransitionTo(...)`. `PaymentStatusTest` checks all 36 (from, to) pairs.
- The mock bank approves and captures in one call, so on approval the service runs `authorize()` then `capture()`.
- Every status change on the `Payment` entity goes through one private method, `transitionTo(...)`. An illegal move throws `InvalidStateTransitionException`, which the API returns as **409 `INVALID_STATE_TRANSITION`**.
- `decline(reason)` and `fail(reason)` also store a `failureReason`.
- **DECLINED is final and must never be retried.** FAILED means an internal problem, such as a timeout or an open circuit.
- `Payment` has a `@Version` field, so concurrent updates (for example a refund racing a capture) cannot silently overwrite each other.

### Idempotency key lifecycle (`IdempotencyStatus`)
| Status | Meaning | A retry with the same key and payload gets |
|---|---|---|
| `PENDING` | Key claimed; the bank call is in flight | 409 `IDEMPOTENCY_REQUEST_IN_PROGRESS` |
| `COMPLETED` | Payment reached a final result | The stored payment (no new charge) |
| `FAILED` | Processing crashed mid-flight (set by the cleanup job) | To be decided in step 2c |

Keys expire **24 hours** after creation (`expires_at`). `IdempotencyKeyRepository.deleteExpired(now)` removes expired keys; the scheduled job that calls it isn't built yet.

---

## 4. Code Layout

```
com.sentinelpay.payment
├── PaymentServiceApplication
├── entity/       Payment, IdempotencyKey, Outbox
├── enums/        PaymentStatus (state machine), IdempotencyStatus
├── repository/   PaymentRepository, IdempotencyKeyRepository, OutboxRepository
├── dto/          PaymentRequest (+ nested PaymentMethod), PaymentResponse, RefundResponse
├── exception/    GlobalExceptionHandler + IdempotencyConflictException,
│                 InvalidStateTransitionException, PaymentNotFoundException,
│                 UnauthorizedPaymentAccessException
└── security/     SecurityConfig, JwtAuthenticationFilter, JwtTokenValidator, CorrelationIdFilter
```

### DTOs (match the assignment spec, section 3.7)
- **`PaymentRequest`**: `merchantOrderId`, `amount` (BigDecimal, ≥ 0.01), `currency` (`USD|EUR|GBP|INR`), `paymentMethod` (`type=CARD`, `cardToken`, `last4` = 4 digits, `brand`), `description` (≤ 255 characters). Validated with Bean Validation.
- **`PaymentResponse`**: `paymentId`, `merchantOrderId`, `status`, `amount`, `currency`, `maskedCard`, `failureReason`, `createdAt`, `updatedAt`. It **never** includes `cardToken`, `userId` or `version`. Build it with `PaymentResponse.from(payment)`.
- **`RefundResponse`**: placeholder for the admin refund endpoint. `RefundRequest` does not exist yet.

### Error handling
`GlobalExceptionHandler` turns every error into the shared `ApiError` body from `common-lib`, with the request's correlation ID filled in:

| Exception | HTTP | `errorCode` |
|---|---|---|
| `IdempotencyConflictException` | 409 | `IDEMPOTENCY_KEY_CONFLICT` |
| `InvalidStateTransitionException` | 409 | `INVALID_STATE_TRANSITION` |
| `PaymentNotFoundException` | 404 | `PAYMENT_NOT_FOUND` |
| `AccessDeniedException`, `UnauthorizedPaymentAccessException` | 403 | `ACCESS_DENIED` |
| Bean Validation failure | 400 | `VALIDATION_FAILED` |
| Missing header (e.g. `Idempotency-Key`) | 400 | `MISSING_REQUIRED_HEADER` |
| Malformed JSON body | 400 | `MALFORMED_REQUEST` |
| Anything else | 500 | `INTERNAL_ERROR` |

Missing or invalid JWT → **401 `AUTHENTICATION_REQUIRED`** (from `SecurityConfig`).

---

## 5. Security

- `JwtTokenValidator` checks the HS256 signature and expiry, and requires `sub` and a UUID `userId` claim. It reads the `roles` claim. The secret must be at least 32 bytes.
- `JwtAuthenticationFilter` sets the Spring Security principal to the **userId (UUID string)**, so ownership checks can compare it directly against `payment.userId`.
- `SecurityConfig` is stateless, with CSRF disabled. `/actuator/health` and `/actuator/info` are public; everything else requires authentication. `@EnableMethodSecurity` is on, so endpoints can use `@PreAuthorize("hasRole('ADMIN')")`.
- `CorrelationIdFilter` runs first. It reuses or generates `X-Correlation-Id`, puts it in the SLF4J MDC, and echoes it in the response header.

---

## 6. Configuration & Environment Variables

| Variable | Property | Default | Description |
|---|---|---|---|
| `DB_HOST` / `DB_PORT` / `DB_NAME` | `spring.datasource.url` | `localhost` / `5432` / `sentinelpay_payment` | PostgreSQL location |
| `DB_USERNAME` / `DB_PASSWORD` | `spring.datasource.*` | `sentinelpay` / `sentinelpay` | DB credentials |
| `JWT_SECRET` | `jwt.secret` | *(development fallback string)* | Must equal `auth-service`'s secret, or every token will be rejected |

> ⚠️ The `JWT_SECRET` fallback value is a hardcoded secret, which the assignment forbids. Remove the default before submission.

---

## 7. Implementation Progress

| # | Scope | Status |
|---|---|---|
| 1 | Flyway V1–V6, entities, repositories, `PaymentStatus` state machine, idempotency key TTL | ✅ Done |
| 2 | DTOs, `GlobalExceptionHandler`, domain exceptions | ✅ Done |
| 3 | JWT security (defense in depth) + correlation ID filter | ✅ Done |
| 4 | `PaymentController` + `PaymentService` with idempotency (sequential, conflict, concurrent race) | 📋 Next |
| 5 | Bank client + Resilience4j (circuit breaker, 3s time limiter, retry, bulkhead) | 📋 Planned |
| 6 | Outbox poller → Kafka `payment-events` (partition key `paymentId`) | 📋 Planned |
| 7 | Admin refund endpoint (`RefundRequest`, `@PreAuthorize`) | 📋 Planned |
| 8 | Testcontainers integration tests, incl. the 20-thread same-key concurrency test | 📋 Planned |
| 9 | Dockerfile, JSON structured logging | 📋 Planned |

### Tests today
| Test | Covers |
|---|---|
| `enums/PaymentStatusTest` | All 36 (from, to) transition pairs; DECLINED is terminal |
| `entity/PaymentTest` | Legal and illegal state transitions, `failureReason`, `PaymentResponse` never leaking the card token |
| `entity/IdempotencyKeyTest` | Starts PENDING, 24h expiry boundary, payload-hash matching, status changes |
| `security/JwtTokenValidatorTest` | Valid, expired, tampered and malformed tokens; short-secret rejection |
| `security/SecurityConfigTest` | `@WebMvcTest` 401/403 matrix, `ApiError` body, correlation ID header |

---

## 8. How to Run Locally

```bash
# 1. Start Postgres
docker-compose up -d postgres

# 2. Build (installs common-lib) and run
./mvnw clean install
./mvnw -pl payment-service spring-boot:run
# Windows:
.\mvnw.cmd -pl payment-service spring-boot:run

# 3. Run only this module's tests
./mvnw test -pl payment-service -am
```

At the moment only `GET http://localhost:8082/actuator/health` responds. Every other path returns 401 without a token.

> ⚠️ With a valid token, an unknown path likely returns **500** instead of 404. Spring reports a missing route by throwing `NoResourceFoundException`, and the catch-all `@ExceptionHandler(Exception.class)` would catch it first. This hasn't been tested. Map `NoResourceFoundException` to 404 in `GlobalExceptionHandler`.
