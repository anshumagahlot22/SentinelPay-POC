# SentinelPay — AI Assistant Context (Claude)

> **⚠️ LIVING DOCUMENT — KEEP THIS FILE & README.md IN SYNC WITH THE CODEBASE**
>
> This file is the single source of truth for AI assistants working on this project.
> **You MUST update this file and the main [README.md](./README.md)** whenever you make changes that affect:
> - Module structure (new modules added/removed, port changes)
> - Database schema (new tables, column changes, new migrations)
> - API endpoints (new routes, changed contracts, new DTOs)
> - Conventions & patterns (new coding standards, architectural decisions)
> - Dependencies (new libraries, version bumps)
> - Docker/infrastructure (new services in docker-compose, env vars)
> - File organization (new directories, restructured packages)
>
> **When updating:** Modify the relevant section below — do not append a changelog.
> The goal is that reading this file gives an accurate snapshot of the project's **current** state.

## Project Overview

SentinelPay is a **proof-of-concept payment processing platform** built with Java 21, Spring Boot 3.x, and Spring Cloud. It demonstrates idempotent payment processing, circuit breaker resilience, JWT authentication, and event-driven architecture via Kafka.

## Architecture

```
Client → api-gateway (JWT check, rate limit)
  → payment-service (idempotency → circuit-breaker-wrapped bank call → persist → publish PaymentEvent)
  → Kafka → ledger-service (idempotent consume → append ledger entry)
```

### Modules (Maven multi-module monorepo)

| Module | Port | Purpose | Storage | Status |
|--------|------|---------|---------|--------|
| `common-lib` | — | Shared DTOs (`ApiError`), the `PaymentEvent` Kafka contract, enums (`Role`), utilities (`TokenHashUtil`, `CardMaskingUtil`) | — | ✅ Implemented (Foundation, tested) |
| `auth-service` | 8081 | JWT issuance (login/register/refresh), user/role management, token cleanup | PostgreSQL (`sentinelpay_auth`) | ✅ Implemented (API & DB). Exception-handler tests only; no Dockerfile |
| `payment-service` | 8082 | Payment processing, idempotency, circuit breaker, outbox publishing | PostgreSQL (`sentinelpay_payment`) | 🟡 Endpoints, idempotency (race-tested on Postgres), bank client, partial refunds, outbox writes and key cleanup done. Outbox → Kafka publisher and Resilience4j still to come |
| `ledger-service` | 8083 | Kafka consumer, append-only transaction ledger, admin read API | PostgreSQL (`sentinelpay_ledger`) | ✅ Implemented: idempotent consumer (`ON CONFLICT (event_id) DO NOTHING`), DLT, 3-layer append-only, Testcontainers Kafka + Postgres tests |
| `api-gateway` | 8080 | Spring Cloud Gateway — JWT validation, rate limiting (Redis), routing, correlation IDs | Redis (rate-limit counters) | ✅ Implemented: role matrix, per-user token bucket, standard 401/403/429/503/504 bodies, Testcontainers Redis tests |
| `mock-bank-service` | 8085 | Configurable mock bank (success/decline/slow/down), idempotent per `paymentId` | In-memory | ✅ Implemented, tested |

### Database Model (auth-service — 4-table RBAC)

- `users` — identity (UUID PK, username, email, password_hash, enabled)
- `roles` — role definitions (UUID PK, name UNIQUE, description) — seeded via Flyway migration V2
- `user_roles` — join table (composite PK: user_id, role_id)
- `refresh_tokens` — session management (token stored as SHA-256 hash, not plaintext; with revocation flag and expiry)

### Database Model (payment-service — Flyway V1–V7)

- `payments` — UUID PK, user_id, amount `NUMERIC(19,4)`, currency, status (enum as STRING), card_token, masked_card, correlation_id, merchant_order_id (V4, indexed), description (V4), brand (V4), failure_reason (V5), refunded_amount (V7, `CHECK 0 ≤ refunded_amount ≤ amount`), `version` (`@Version` optimistic lock), audit columns
- `refunds` (V7) — refund_id UUID PK, payment_id FK, amount (`CHECK > 0`), currency, reason, correlation_id, created_by (admin's userId), created_at. One row per partial refund
- `idempotency_keys` — idempotency_key UUID PK (its uniqueness is the exactly-once guarantee), payment_id (NOT NULL, FK → payments; the payment row is inserted first in the same transaction), payload_hash (SHA-256), status (`IdempotencyStatus`: `PENDING | COMPLETED | FAILED`, CHECK constraint, V6), expires_at (V6, indexed; created_at + 24h TTL)
- `outbox` — BIGSERIAL id, event_type, JSONB payload (a serialized `PaymentEvent`), processed flag (partial index on unprocessed rows). Written in the same transaction as the payment change by `OutboxEventWriter` (`Propagation.MANDATORY`)

### Database Model (ledger-service — Flyway V1–V2)

- `ledger_entries` (V1) — entry_id UUID PK, **event_id UNIQUE** (consumer idempotency), payment_id, user_id, merchant_order_id, entry_type (`CHARGE | REFUND`, CHECK), amount `NUMERIC(19,4)` (CHECK: charges > 0, refunds < 0), currency, correlation_id, occurred_at, recorded_at. Index on (payment_id, recorded_at)
- V2: trigger that rejects every UPDATE and DELETE on `ledger_entries` (append-only at DB level; also `@Immutable` entity and a repository with no save/delete)
- `PAYMENT_CAPTURED` → CHARGE, `PAYMENT_REFUNDED` → REFUND (negated); DECLINED and FAILED write nothing

### Key Technologies

- **Java 21**, **Spring Boot 3.3.5**, **Spring Cloud 2023.0.3**
- **Spring Cloud Gateway** (reactive, Netty-based)
- **Spring Security** with JWT (jjwt 0.12.6, HS256 signing)
- **Resilience4j** 2.2.0 (circuit breaker, time limiter, retry, bulkhead)
- **Apache Kafka** for payment events
- **PostgreSQL 16** with Flyway migrations (`ddl-auto: validate`)
- **Redis 7** for API gateway rate limiting
- **Testcontainers** 1.20.1 for integration tests
- **Docker Compose** for infrastructure orchestration

## Conventions & Patterns

### Code Style
- **DTOs**: Java `record` types at API boundaries. Never expose JPA entities over the wire.
- **Money**: Always `BigDecimal`, never `double`/`float`. This is a hard fail in the rubric.
- **Card data**: Never store or log raw PAN. Use `cardToken` (tokenized reference) and `maskedCard` (`**** **** **** 1234`). `CardMaskingUtil` in common-lib handles masking.
- **Enums**: Stored as `@Enumerated(EnumType.STRING)`, never ordinals.
- **Exceptions**: Custom domain exceptions (`IdempotencyConflictException`, etc.) caught by `@RestControllerAdvice` → standard `ApiError` response body.
- **Logging**: Structured JSON logs. Correlation ID in every log line via MDC. Card data masked.

### Database
- **Flyway** manages all schema migrations (`src/main/resources/db/migration/V*__*.sql`)
- Hibernate validates schema only (`ddl-auto: validate`)
- `TIMESTAMPTZ` for all timestamps (timezone-aware)
- UUID primary keys (prevents enumeration attacks)
- Optimistic locking (`@Version`) on payment records

### Payment State Machine
```
CREATED ──► AUTHORIZED ──► CAPTURED ──► PARTIALLY_REFUNDED ──► REFUNDED
  │  │           │             │                ▲  (more partial refunds)
  │  ▼           ▼             └────────────────┘
  │ DECLINED   FAILED          CAPTURED ──► REFUNDED (full refund in one go)
  ▼
FAILED
```
- Allowed: `CREATED → AUTHORIZED | DECLINED | FAILED`, `AUTHORIZED → CAPTURED | FAILED`, `CAPTURED → PARTIALLY_REFUNDED | REFUNDED`, `PARTIALLY_REFUNDED → PARTIALLY_REFUNDED | REFUNDED`. DECLINED, FAILED and REFUNDED are terminal
- The mock bank approves and captures in one call, so on approval the service runs `authorize()` then `capture()`
- `PaymentStatusTest` asserts the full 7x7 transition matrix
- Rules live in `PaymentStatus.canTransitionTo(...)`. Every `Payment` status method (`authorize`, `capture`, `decline(reason)`, `fail(reason)`, `refund(amount)`) goes through the private `Payment.transitionTo(...)`, which throws `InvalidStateTransitionException` (→ 409 `INVALID_STATE_TRANSITION`) on an illegal move
- `decline(reason)` / `fail(reason)` store `failureReason` (exposed in `PaymentResponse`)
- `DECLINED`: Bank rejected — **never retry**
- `FAILED`: Internal error (bank unreachable, timeout, circuit breaker, crash before the bank answered). The money was not taken; the client retries with a **new** Idempotency-Key
- Refunds: admin-only, from `CAPTURED` or `PARTIALLY_REFUNDED`. `Payment.refund(amount)` adds to `refundedAmount` and throws `RefundAmountExceededException` (→ 422) past the captured amount; status becomes `REFUNDED` when fully refunded
- Ledger entries are **append-only** — no updates or deletes, enforced at code level

### Security
- JWT validated at API gateway AND at each downstream service (defense in depth)
- Roles: `ROLE_USER` (create payments, view own), `ROLE_ADMIN` (view all, refund, query ledger)
- Secrets via environment variables: `JWT_SECRET`, `DB_PASSWORD`, etc. — never hardcoded
- Refresh tokens stored as SHA-256 hashes in DB (rotation with reuse detection)
- BCrypt password hashing (strength 12)
- Pre-seeded test accounts: `admin` (`Admin@123456`) and `user` (`User@123456`)
- Gateway (`api-gateway`): OAuth2 resource server, HS256 with the shared `JWT_SECRET`, token must carry `userId`. Matrix: auth register/login/refresh and actuator health public; `POST /api/v1/payments/*/refunds` and `/api/v1/ledger/**` ADMIN; other payment paths USER or ADMIN; anything else authenticated
- Gateway strips the client's `Cookie` and `X-Forwarded-For`; rate-limit key is `user:<userId>` or `ip:<socket address>` (never a client header)

### Kafka
- Topic: `payment-events`
- Partition key: `paymentId` (ordering per payment)
- Consumer idempotency via `eventId`: unique `ledger_entries.event_id` + `INSERT ... ON CONFLICT DO NOTHING`; offsets committed per record after processing
- DLQ `payment-events.DLT`: `DefaultErrorHandler` + `DeadLetterPublishingRecoverer` after 3 retries 1s apart; malformed events (`InvalidPaymentEventException`) go straight to the DLT
- Topic created with 3 partitions; ledger listener concurrency 3
- Transactional outbox pattern for crash-safe publishing

### Idempotency (CORE)
- `POST /payments` requires `Idempotency-Key` header (UUID)
- Same key + same payload → return original result (200, no re-charge). First call returns 201
- Same key + different payload → 409 `IDEMPOTENCY_KEY_CONFLICT`. The payload hash is `RequestFingerprint.of(userId, request)`: SHA-256 of a canonical string (amounts via `stripTrailingZeros`, userId included so another user's key never matches)
- Concurrent same key → exactly one charge. **How:** `PaymentService` first runs a short "claim" transaction that inserts the `CREATED` payment and a `PENDING` key together. The primary key on `idempotency_keys` lets exactly one insert win; losers get `DataIntegrityViolationException`, reload the key and replay (409 `IDEMPOTENCY_REQUEST_IN_PROGRESS` + `Retry-After: 1` while it is still PENDING). The bank call happens **outside** any transaction, then a second transaction records the result, completes the key and writes the outbox event
- `IdempotencyKey` and `Refund` implement `Persistable<UUID>` so `save()` always INSERTs. Without it Spring Data would `merge()` an entity with an assigned id and could silently overwrite another request's key
- Keys persisted with a 24h TTL. `IdempotencyKeyCleanupJob` (every 10m) deletes expired keys and recovers keys stuck in PENDING for 5m after a crash (payment → FAILED + `PAYMENT_FAILED` event, or key → COMPLETED if the payment already finished). Disable with `payment.idempotency.cleanup-enabled=false`
- The bank call carries `paymentId` as the bank-side idempotency reference; the mock bank must treat a repeated `paymentId` as the same charge

### Resilience (Resilience4j wrapping bank gateway call)
- Circuit breaker: opens after configurable failure rate
- Time limiter: 3s timeout on bank calls
- Retry: transient errors only, NEVER retry declines
- Bulkhead: cap concurrent bank calls
- States exposed via Actuator: CLOSED → OPEN → HALF_OPEN → CLOSED
- Today (before Resilience4j): `HttpBankClient` (RestClient, connect 2s / read 5s, `bank.base-url`) maps 5xx and connection errors to `BankUnavailableException`, which `PaymentService` turns into a FAILED payment and 503 `PAYMENT_GATEWAY_UNAVAILABLE`. A decline is a normal `BankChargeResult`, never an exception, so nothing can retry it

## Hard Constraints (Red-Flag Fails)

1. **No path to double charge** — under client retries, Kafka redeliveries, or concurrent duplicates
2. **No full card numbers** in logs, DB, or API responses — only tokenized refs and masked display
3. **No downstream services reachable without auth** — only via gateway in Docker network
4. **Never retry declined payments** — decline is final
5. **Must have concurrency test for idempotency** — ExecutorService firing N parallel requests
6. **Money as BigDecimal only** — floating point for money = automatic fail

## Testing Strategy

- **Unit tests**: Payment state transitions, idempotency logic, validation (Mockito for bank client)
- **Integration tests**: Testcontainers (Postgres + Kafka + Redis)
  - Happy path end-to-end
  - Idempotency: sequential duplicate, conflicting payload, concurrent race
  - Ledger consumer idempotency under duplicate events
  - Circuit breaker state transitions
- **Security tests**: `@WebMvcTest` / `spring-security-test` — 401/403 matrix

### Tests that exist today
- `common-lib`: `ApiErrorTest`, `RoleTest`, `CardMaskingUtilTest`, `PaymentEventTest`
- `payment-service` unit: `PaymentStatusTest` (7x7 transition matrix), `PaymentTest` (transitions, partial refunds, no card-token leak), `IdempotencyKeyTest`, `JwtTokenValidatorTest`, `SecurityConfigTest`, `HttpBankClientTest` (`MockRestServiceServer`), `PaymentServiceTest` (claim/replay/conflict/decline/bank down/refunds), `PaymentControllerTest` (`@WebMvcTest` with real security: 401/403 matrix, status codes, error codes), `IdempotencyKeyCleanupJobTest`
- `payment-service` integration: `PaymentIdempotencyIntegrationTest` (Testcontainers Postgres, real HTTP + security, counting bank stub): happy path + outbox row, sequential replay, payload conflict, **20 concurrent requests with one key → exactly one bank charge, one payment, one outbox row**, refund cap
- Testcontainers needs Docker. `payment-service/src/test/resources/docker-java.properties` pins `api.version=1.44` because Docker Engine 29+ rejects the old default API version
- `auth-service`: `GlobalExceptionHandlerTest` (404/405/400 instead of 500)
- `mock-bank-service`: `BankSimulatorTest` (modes, decline token, per-paymentId replay, 20-thread race → one decision), `MockBankApiTest`
- `ledger-service`: `LedgerServiceTest` (unit), `LedgerIntegrationTest` (Testcontainers Postgres + Kafka: capture/refund entries, duplicate event → one row, poison message → DLT and consumer keeps going, UPDATE/DELETE rejected by trigger, ADMIN-only read API 401/403)
- `api-gateway`: `GatewayIntegrationTest` (Testcontainers Redis + in-process HTTP stub: 401 missing/tampered/expired, 403 matrix, header and correlation ID propagation, down service 503, unknown path 404, 50-request burst → 429s with `RATE_LIMIT_EXCEEDED`)
- Every module with Testcontainers has `src/test/resources/docker-java.properties` (`api.version=1.44`)
- Total: 134 tests, all passing (`mvn clean test`)

## Observability

- **Correlation ID**: `X-Correlation-Id` header generated at gateway if absent, propagated to all downstream services and into Kafka headers. One request traceable: gateway → payment → Kafka → ledger.
- **Structured JSON logs**: All services log in JSON format (Logback/Logstash encoder). Card data masked in all log output.
- **MDC**: Correlation ID injected into SLF4J MDC — every log line includes it automatically.
- **Actuator**: Health endpoints (`/actuator/health`) + circuit breaker metrics (`/actuator/circuitbreakers`) exposed. Full tracing/Grafana = stretch goal only.

## Build & Run

### Current Running Mode (Infrastructure in Docker, Services via Maven/IDE)
```bash
# 1. Start backing infrastructure (PostgreSQL, Redis, Kafka, Zookeeper)
docker-compose up -d

# 2. Build implemented modules
./mvnw clean install

# 3. Run auth-service
./mvnw -pl auth-service spring-boot:run

# 4. Run payment-service. JWT_SECRET and DB_PASSWORD have no defaults (see .env.example);
#    JWT_SECRET must be identical for auth-service and payment-service.
#    BANK_BASE_URL defaults to http://localhost:8085 (mock-bank-service)
./mvnw -pl payment-service spring-boot:run

# 5. Run the rest (same JWT_SECRET everywhere; DB_PASSWORD for ledger-service)
./mvnw -pl mock-bank-service spring-boot:run   # MOCK_BANK_MODE=SUCCESS|DECLINE|SLOW|DOWN
./mvnw -pl ledger-service spring-boot:run      # KAFKA_BOOTSTRAP_SERVERS defaults to localhost:9092
./mvnw -pl api-gateway spring-boot:run         # REDIS_HOST/REDIS_PORT, *_SERVICE_URL

# Run all tests / one module's tests
./mvnw test
./mvnw test -pl payment-service -am
```

### Full-Stack Docker Mode (Target State upon completion of microservices)
```bash
# Orchestrates all microservice images + backing infrastructure
docker-compose up --build
```

## File Organization

```
sentinelpay-poc/
├── pom.xml                    # Parent POM (BOM management)
├── docker-compose.yml         # Supporting infra (Postgres, Redis, Kafka, ZK)
├── docs/                      # Global / cross-cutting system documentation
│   ├── specifications/        # Assignment specifications & requirements
│   └── adr/                   # [Planned] Architecture Decision Records
├── common-lib/                # [Implemented] Shared contracts & utilities
│   └── README.md              # Library contracts & exported packages (incl. PaymentEvent)
├── auth-service/              # [Implemented] JWT auth + user management
│   ├── README.md              # Service documentation & API quickstart
│   └── docs/                  # Service-specific implementation plans & specs
├── payment-service/           # [In progress] Payment processing (core)
│   ├── README.md              # Schema, state machine, DTOs, security, progress table
│   └── src/main/java/com/sentinelpay/payment/
│       ├── controller/                    # PaymentController (create, get, list, refund)
│       ├── service/                       # PaymentService, RequestFingerprint, OutboxEventWriter, PaymentResult
│       ├── bank/                          # BankClient, HttpBankClient, BankChargeRequest/Result
│       ├── scheduler/                     # IdempotencyKeyCleanupJob
│       ├── config/                        # BankClientConfig (RestClient), ClockConfig
│       ├── entity/  enums/  repository/   # Payment, Refund, IdempotencyKey, Outbox, PaymentStatus, IdempotencyStatus
│       ├── dto/                           # PaymentRequest, PaymentResponse, RefundRequest, RefundResponse, PageResponse
│       ├── exception/                     # GlobalExceptionHandler + domain exceptions
│       └── security/                      # SecurityConfig, JWT filter/validator, CorrelationIdFilter
├── ledger-service/            # [Implemented] Append-only ledger (com.sentinelpay.ledger)
│   └── kafka/ service/ entity/ repository/ controller/ dto/ config/ security/ exception/
├── api-gateway/               # [Implemented] Edge routing + security (com.sentinelpay.gateway)
│   └── filter/ (CorrelationIdWebFilter, RateLimitResponseWebFilter) security/ config/ error/
├── mock-bank-service/         # [Implemented] Configurable bank stub (com.sentinelpay.bank)
│   └── controller/ service/ (BankSimulator) dto/ config/
└── demo/                      # [Planned] Demo scripts for 11 required scenarios
```

## Deliverables & Progress Tracker

1. **Git repository** — mono-repo, incremental feature branch history
2. **`docker-compose.yml`** — infrastructure containers running; application Dockerfiles pending module completion
3. **`README.md`** — architecture diagram (Mermaid), current run & verification instructions, planned demos
4. **ADRs (minimum 3)**:
   - Idempotency key storage & race-condition strategy *(Planned)*
   - Circuit breaker configuration & behavior-when-open choice *(Planned)*
   - Kafka partitioning & ordering strategy *(Planned)*
5. **Demo scripts** — curl/.http files for 11 required scenarios *(Planned)*
6. **Postman collection or `.http` files** for all endpoints *(Auth service endpoints ready)*

## Known Gaps & Open Decisions (current code)

- **Outbox is written but not published:** rows accumulate in `outbox` until the polling publisher (→ Kafka `payment-events`, key `paymentId`) is built
- **No Resilience4j yet:** the bank call has plain timeouts only; no circuit breaker, time limiter, retry or bulkhead
- **Refunds are not idempotent by key:** two identical refund requests both apply (optimistic locking only stops lost updates). Acceptable for an admin-only POC; an `Idempotency-Key` on refunds is the fix
- **Stale PENDING recovery assumes bank idempotency:** if the service dies after the bank charged but before recording it, the cleanup job marks the payment FAILED; reconciliation with the bank by `paymentId` is out of scope for the POC
- **No Dockerfiles / full-stack compose yet:** downstream ports are still reachable directly when run locally; Day 3 puts them on an internal Docker network behind the gateway
- **Ledger DLT is not monitored:** messages in `payment-events.DLT` are only logged; replay is manual
- **Docs/ADRs:** `docs/adr/` is empty; no `demo/` scripts or `.http` files yet

## Priority Order (if time-constrained)

1. **Idempotency** (20 pts) — sequential, conflicting, concurrent cases all safe
2. **Circuit breaker** (15 pts) — correct config, demonstrated state transitions
3. **Security** (15 pts) — gateway + defense in depth, role matrix correct
4. **Test quality** (15 pts) — Testcontainers, concurrency test, security matrix
5. **Kafka + outbox** (10 pts) — no lost events on crash, DLQ, partitioning
6. **Data layer** (10 pts) — locking, state machine, append-only ledger
7. **API Gateway** (5 pts) — rate limiting, service isolation
8. **Code quality** (5 pts) — clean boundaries, error handling
9. **ADRs/README/demos** (5 pts) — reproducible, well-reasoned

## Required Demos (11 Scenarios)

| # | Scenario | Expected | Status |
|---|----------|----------|--------|
| 1 | Happy path payment with valid JWT | 201 CAPTURED, ledger entry | 📋 Planned |
| 2 | No/expired/tampered JWT | 401 at gateway | 🟡 Covered by gateway integration test; demo script pending |
| 3 | USER reads other's payment; USER tries admin refund | 403 | 🟡 Covered by payment + gateway tests; demo script pending |
| 4 | Retry same Idempotency-Key (sequential) | Same payment ID, one charge | 🟡 Covered by integration test; demo script pending |
| 5 | 20 concurrent requests, same key | Exactly one charge | 🟡 Covered by integration test; demo script pending |
| 6 | Same key, different payload | 409 Conflict | 🟡 Covered by integration test; demo script pending |
| 7 | Mock bank fails → requests | Circuit opens, fast 503s, recovery | 📋 Planned |
| 8 | Mock bank 10s delay | Time limiter at 3s, bulkhead evidence | 📋 Planned |
| 9 | Duplicate Kafka event | No duplicate ledger entry | 🟡 Covered by ledger integration test; needs the outbox publisher for an end-to-end demo |
| 10 | Kill after DB commit, before publish | Event arrives after restart (outbox) | 📋 Planned |
| 11 | Burst 50 requests from one user | 429 rate limit | 🟡 Covered by gateway integration test; demo script pending |

## API Contracts (Key Endpoints)

### Implemented (`auth-service` :8081)
- `POST /api/v1/auth/register` — public, creates user with `ROLE_USER`
- `POST /api/v1/auth/login` — public, returns JWT access token (15m) + refresh token (7d)
- `POST /api/v1/auth/refresh` — public, rotates refresh token with reuse detection
- `GET /actuator/health` — service health check

### Implemented (`payment-service` :8082)
- `POST /api/v1/payments` — `ROLE_USER`, `Idempotency-Key` header (UUID) required. 201 + `Location` on first call, 200 on replay. Bank decline is still 201 with `status: DECLINED` and `failureReason`; bank down is 503 `PAYMENT_GATEWAY_UNAVAILABLE`
- `GET /api/v1/payments/{id}` — owner or `ROLE_ADMIN`; anyone else gets 403
- `GET /api/v1/payments?page=&size=` — own payments (all for admin), newest first, `size` capped at 100, returned as `PageResponse`
- `POST /api/v1/payments/{id}/refunds` — `ROLE_ADMIN`, body `{amount, reason}`; 201 with `RefundResponse` (`paymentStatus`, `totalRefunded`)
- `GET /actuator/health`
- `PaymentRequest` / `PaymentResponse` records match spec §3.7. `PaymentResponse` exposes only `maskedCard` (never `cardToken`, `userId` or `version`); build it with `PaymentResponse.from(payment)`
- Error codes: `IDEMPOTENCY_KEY_CONFLICT`, `IDEMPOTENCY_REQUEST_IN_PROGRESS` (+ `Retry-After`), `INVALID_STATE_TRANSITION`, `CONCURRENT_MODIFICATION` (409), `REFUND_AMOUNT_EXCEEDED` (422), `PAYMENT_NOT_FOUND` / `NOT_FOUND` (404), `METHOD_NOT_ALLOWED` (405), `ACCESS_DENIED` (403), `AUTHENTICATION_REQUIRED` (401), `VALIDATION_FAILED` / `MISSING_REQUIRED_HEADER` / `MALFORMED_REQUEST` / `INVALID_PARAMETER` (400), `PAYMENT_GATEWAY_UNAVAILABLE` (503), `INTERNAL_ERROR` (500)
- The JWT principal is the user's UUID string (from the `userId` claim); roles come from the `roles` claim

### Implemented (`ledger-service` :8083)
- `GET /api/v1/ledger/entries?paymentId=&page=&size=` — `ROLE_ADMIN` only; entries of one payment in order, or all entries paged (`size` 1–100), as `PageResponse<LedgerEntryResponse>`

### Implemented (`mock-bank-service` :8085, internal only)
- `POST /api/v1/bank/charges` — body `{paymentId, merchantOrderId, amount, currency, cardToken}`, response `{paymentId, approved, authorizationCode, declineReason}`. Idempotent per `paymentId` (a replay returns the first decision). A `cardToken` starting `tok_decline` is always declined. 503 `BANK_UNAVAILABLE` in DOWN mode
- `GET|PUT /api/v1/bank/admin/behavior` — read or set `{mode, delayMs}`; `POST /api/v1/bank/admin/reset` (204) clears decisions and counters

### Gateway (`api-gateway` :8080)
- Routes `/api/v1/auth/**` → auth (5 req/s, burst 10), `/api/v1/payments/**` → payment and `/api/v1/ledger/**` → ledger (10 req/s, burst 20)
- Own error codes: `RATE_LIMIT_EXCEEDED` (429, `Retry-After`), `SERVICE_UNAVAILABLE` (503), `GATEWAY_TIMEOUT` (504), `NOT_FOUND` (404), plus `AUTHENTICATION_REQUIRED` / `ACCESS_DENIED`

### Standard Error Response (all non-2xx)
```json
{
  "timestamp": "2026-07-08T10:16:02Z",
  "status": 409,
  "errorCode": "IDEMPOTENCY_KEY_CONFLICT",
  "message": "Idempotency-Key was already used with a different request payload",
  "correlationId": "b3f2a1d0-11aa-42cd-9e77-5f0c8d2a4e61",
  "path": "/api/v1/payments"
}
```
