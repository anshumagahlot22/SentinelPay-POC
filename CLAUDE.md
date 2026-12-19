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
| `auth-service` | 8081 | JWT issuance (login/register/refresh), user/role management, token cleanup | PostgreSQL (`sentinelpay_auth`) | ✅ Implemented (API & DB), unit tests for login and error mapping |
| `payment-service` | 8082 | Payment processing, idempotency, circuit breaker, outbox publishing | PostgreSQL (`sentinelpay_payment`) | ✅ Implemented: endpoints, idempotency (race-tested on Postgres), Resilience4j-wrapped bank client, partial refunds, transactional outbox + Kafka relay, key cleanup |
| `ledger-service` | 8083 | Kafka consumer, append-only transaction ledger, admin read API | PostgreSQL (`sentinelpay_ledger`) | ✅ Implemented: idempotent consumer (`ON CONFLICT (event_id) DO NOTHING`), DLT, 3-layer append-only, Testcontainers Kafka + Postgres tests |
| `api-gateway` | 8080 | Spring Cloud Gateway — JWT validation, rate limiting (Redis), routing, correlation IDs | Redis (rate-limit counters) | ✅ Implemented: role matrix, per-user token bucket, standard 401/403/429/503/504 bodies, Testcontainers Redis tests |
| `mock-bank-service` | 8085 | Configurable mock bank (success/decline/slow/down), idempotent per `paymentId` | In-memory | ✅ Implemented, tested |

### Database Model (auth-service — 4-table RBAC)

- `users` — identity (UUID PK, username, email, password_hash, enabled)
- `roles` — role definitions (UUID PK, name UNIQUE, description) — seeded via Flyway migration V2
- `user_roles` — join table (composite PK: user_id, role_id)
- `refresh_tokens` — session management (token stored as SHA-256 hash, not plaintext; with revocation flag and expiry)

### Database Model (payment-service — Flyway V1–V8)

- `payments` — UUID PK, user_id, amount `NUMERIC(19,4)`, currency, status (enum as STRING), card_token, masked_card, correlation_id, merchant_order_id (V4, indexed), description (V4), brand (V4), failure_reason (V5), refunded_amount (V7, `CHECK 0 ≤ refunded_amount ≤ amount`), `version` (`@Version` optimistic lock), audit columns
- `refunds` (V7) — refund_id UUID PK, payment_id FK, amount (`CHECK > 0`), currency, reason, correlation_id, created_by (admin's userId), created_at. One row per partial refund
- `idempotency_keys` — idempotency_key UUID PK (its uniqueness is the exactly-once guarantee), payment_id (NOT NULL, FK → payments; the payment row is inserted first in the same transaction), payload_hash (SHA-256), status (`IdempotencyStatus`: `PENDING | COMPLETED | FAILED`, CHECK constraint, V6), expires_at (V6, indexed; created_at + 24h TTL)
- `outbox` — BIGSERIAL id, event_type, JSONB payload (a serialized `PaymentEvent`), processed flag, aggregate_id (V8, the paymentId, used as the Kafka key), published_at (V8), publish_attempts (V8); partial index on unprocessed rows by id. Written in the same transaction as the payment change by `OutboxEventWriter` (`Propagation.MANDATORY`); moved to Kafka by `OutboxPublisher`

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
- In Docker only the gateway port (8080) is published; downstream services, PostgreSQL, Kafka and Redis are internal to `sentinelpay-net`. The mock bank's control port is bound to `127.0.0.1:8085` for the demo scripts

### Kafka
- Topic: `payment-events`
- Partition key: `paymentId` (ordering per payment)
- Consumer idempotency via `eventId`: unique `ledger_entries.event_id` + `INSERT ... ON CONFLICT DO NOTHING`; offsets committed per record after processing
- DLQ `payment-events.DLT`: `DefaultErrorHandler` + `DeadLetterPublishingRecoverer` after 3 retries 1s apart; malformed events (`InvalidPaymentEventException`) go straight to the DLT
- Topic created with 3 partitions; ledger listener concurrency 3
- Transactional outbox: `OutboxPublisher` polls every 500ms, locks the oldest unpublished rows (`FOR UPDATE SKIP LOCKED`, batch 50), sends with key = paymentId and headers `X-Correlation-Id`, `eventId`, `eventType`, waits for the ack (`acks=all`, idempotent producer), marks the row published. A failed send stops the batch (keeps per-payment order). At-least-once; the ledger dedupes by `eventId`. Disable with `payment.outbox.publisher.enabled=false`
- `@Scheduled` delays are plain milliseconds or ISO-8601 (`PT10M`): Spring 6.1 does not read `10m` there

### Idempotency (CORE)
- `POST /payments` requires `Idempotency-Key` header (UUID)
- Same key + same payload → return original result (200, no re-charge). First call returns 201
- Same key + different payload → 409 `IDEMPOTENCY_KEY_CONFLICT`. The payload hash is `RequestFingerprint.of(userId, request)`: SHA-256 of a canonical string (amounts via `stripTrailingZeros`, userId included so another user's key never matches)
- Concurrent same key → exactly one charge. **How:** `PaymentService` first runs a short "claim" transaction that inserts the `CREATED` payment and a `PENDING` key together. The primary key on `idempotency_keys` lets exactly one insert win; losers get `DataIntegrityViolationException`, reload the key and replay (409 `IDEMPOTENCY_REQUEST_IN_PROGRESS` + `Retry-After: 1` while it is still PENDING). The bank call happens **outside** any transaction, then a second transaction records the result, completes the key and writes the outbox event
- `IdempotencyKey` and `Refund` implement `Persistable<UUID>` so `save()` always INSERTs. Without it Spring Data would `merge()` an entity with an assigned id and could silently overwrite another request's key
- Keys persisted with a 24h TTL. `IdempotencyKeyCleanupJob` (every 10m) deletes expired keys and recovers keys stuck in PENDING for 5m after a crash (payment → FAILED + `PAYMENT_FAILED` event, or key → COMPLETED if the payment already finished). Disable with `payment.idempotency.cleanup-enabled=false`
- The bank call carries `paymentId` as the bank-side idempotency reference; the mock bank must treat a repeated `paymentId` as the same charge

### Resilience (Resilience4j wrapping bank gateway call)
- `BankClientConfig` builds the only `BankClient` bean: `ResilientBankClient` around `HttpBankClient` (RestClient, connect 2s / read 4s). Order from the outside in: **Retry → CircuitBreaker → Bulkhead → TimeLimiter → HTTP call**. Settings are the `bank` instances under `resilience4j:` in payment-service `application.yml`; see ADR 0002
- Circuit breaker: count-based window 10, min 5 calls, opens at 50% failures, 10s open, 3 half-open trial calls. Records `BankUnavailableException` (incl. timeouts); ignores our own 4xx (`IllegalStateException`) and bulkhead rejections
- Time limiter: 3s per attempt (`BankTimeoutException`), runs the call on a virtual-thread executor with the MDC copied over
- Retry: 3 attempts, 200ms/400ms backoff, only `BankUnavailableException`; **never** a decline (a normal result) and never a timeout
- Bulkhead: 10 concurrent bank calls, 100ms max wait
- When open: payment marked FAILED, client gets fast 503 `PAYMENT_GATEWAY_UNAVAILABLE`, the bank is not called (no PENDING_RETRY)
- Actuator: `/actuator/circuitbreakers` and `/actuator/circuitbreakerevents` (ADMIN), circuit state also in `/actuator/health` (stays UP when the circuit is open). Through the gateway: `/api/v1/admin/payment/circuitbreakers`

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
- `payment-service` resilience and Kafka: `ResilientBankClientTest` (CLOSED → OPEN → HALF_OPEN → CLOSED, no retry on decline/timeout/4xx, bulkhead cap), `BankResilienceIntegrationTest` (real wiring over HTTP to a stub bank: fast 503 while open, 3s cut-off, admin-only actuator, health stays UP), `OutboxPublisherTest` (keys, headers, batch stops at first failure), `OutboxKafkaIntegrationTest` (Testcontainers Postgres + Kafka: payment → topic keyed by paymentId with correlation header; row committed with no publisher running is delivered later)
- Testcontainers needs Docker. `payment-service/src/test/resources/docker-java.properties` pins `api.version=1.44` because Docker Engine 29+ rejects the old default API version
- `auth-service`: `GlobalExceptionHandlerTest` (404/405/400 instead of 500), `AuthServiceTest` (`expiresIn` = access token lifetime, wrong password stores no token)
- `mock-bank-service`: `BankSimulatorTest` (modes, decline token, per-paymentId replay, 20-thread race → one decision), `MockBankApiTest`
- `ledger-service`: `LedgerServiceTest` (unit), `LedgerIntegrationTest` (Testcontainers Postgres + Kafka: capture/refund entries, duplicate event → one row, poison message → DLT and consumer keeps going, UPDATE/DELETE rejected by trigger, ADMIN-only read API 401/403)
- `api-gateway`: `GatewayIntegrationTest` (Testcontainers Redis + in-process HTTP stub: 401 missing/tampered/expired, 403 matrix, header and correlation ID propagation, down service 503, unknown path 404, admin circuit-breaker route, 50-request burst → 429s with `RATE_LIMIT_EXCEEDED`)
- Every module with Testcontainers has `src/test/resources/docker-java.properties` (`api.version=1.44`)
- Total: 153 tests, all passing (`mvn clean test`)
- End to end: `demo/run-all.sh` runs the 11 scenarios against the Docker stack and checks each outcome

## Observability

- **Correlation ID**: `X-Correlation-Id` header generated at gateway if absent (or unsafe), propagated to all downstream services, into the bank call, the `PaymentEvent` and the Kafka header. One request traceable: gateway → payment → bank → Kafka → ledger.
- **Structured JSON logs**: every service has `logback-spring.xml`; with the `json-logs` profile (set in docker-compose.yml) each line is a JSON object from `LogstashEncoder` with `correlationId` (MDC) and `serviceName`. Without the profile, Boot's console format. No card token or PAN is ever logged (masked card only).
- **MDC**: Correlation ID injected into SLF4J MDC — every log line includes it automatically.
- **Actuator**: Health endpoints (`/actuator/health`) + circuit breaker metrics (`/actuator/circuitbreakers`) exposed. Full tracing/Grafana = stretch goal only.

## Build & Run

### Full stack in Docker (one command)
```bash
cp .env.example .env               # set JWT_SECRET (32+ bytes) and DB_PASSWORD
docker compose up --build          # only http://localhost:8080 (gateway) is published
./demo/run-all.sh                  # the 11 scenarios, PASS/FAIL per check
```
- One root `Dockerfile` (multi-stage, `MODULE` build arg, JRE-alpine, non-root) builds every service
- Compose has health checks; the gateway starts after auth, payment and ledger are healthy

### Services from Maven/IDE (infrastructure in Docker)
```bash
# 1. Start backing infrastructure with its ports published (dev override)
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d postgres redis kafka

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

## File Organization

```
sentinelpay-poc/
├── pom.xml                    # Parent POM (BOM management)
├── Dockerfile                 # One multi-stage image build for every service (MODULE arg)
├── docker-compose.yml         # Full stack: 5 services + Postgres, Kafka, ZK, Redis; only :8080 published
├── docker-compose.dev.yml     # Override that publishes infra ports for IDE runs
├── docs/                      # Global / cross-cutting system documentation
│   ├── specifications/        # Assignment specifications & requirements
│   └── adr/                   # ADRs 0001-0004 (idempotency, circuit breaker, Kafka, outbox)
├── common-lib/                # [Implemented] Shared contracts & utilities
│   └── README.md              # Library contracts & exported packages (incl. PaymentEvent)
├── auth-service/              # [Implemented] JWT auth + user management
│   ├── README.md              # Service documentation & API quickstart
│   └── docs/                  # Service-specific implementation plans & specs
├── payment-service/           # [Implemented] Payment processing (core)
│   ├── README.md              # Schema, state machine, DTOs, security, progress table
│   └── src/main/java/com/sentinelpay/payment/
│       ├── controller/                    # PaymentController (create, get, list, refund)
│       ├── service/                       # PaymentService, RequestFingerprint, OutboxEventWriter, PaymentResult
│       ├── bank/                          # BankClient, HttpBankClient, ResilientBankClient, BankTimeoutException
│       ├── outbox/                        # OutboxPublisher (outbox table → Kafka)
│       ├── scheduler/                     # IdempotencyKeyCleanupJob
│       ├── config/                        # BankClientConfig (RestClient + Resilience4j), KafkaTopicConfig, ClockConfig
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
└── demo/                      # [Implemented] 01-11 scenario scripts, run-all.sh, requests.http
```

## Deliverables & Progress Tracker

1. **Git repository** — mono-repo, incremental feature branch history
2. **`docker-compose.yml`** — ✅ one command brings up gateway, auth, payment, ledger, mock bank, Kafka, Postgres, Redis
3. **`README.md`** — ✅ architecture diagram (Mermaid), run and verification instructions
4. **ADRs** — ✅ `docs/adr/0001`–`0004`: idempotency storage and races, circuit breaker and behaviour when open, Kafka partitioning and ordering, transactional outbox
5. **Demo scripts** — ✅ `demo/01`–`11`, verified end to end on the Docker stack
6. **`.http` file** — ✅ `demo/requests.http` covers every endpoint

## Known Gaps & Open Decisions (current code)

- **Refunds are not idempotent by key:** two identical refund requests both apply (optimistic locking only stops lost updates). Acceptable for an admin-only POC; an `Idempotency-Key` on refunds is the fix
- **Stale PENDING recovery assumes bank idempotency:** if the service dies after the bank charged but before recording it, the cleanup job marks the payment FAILED; reconciliation with the bank by `paymentId` is out of scope for the POC
- **Open circuit rejects, no PENDING_RETRY:** a payment refused while the circuit is open is FAILED; a replay of the same key returns the same 503, so the client uses a new key (ADR 0002)
- **Published outbox rows are kept:** no retention job deletes processed rows yet
- **Ledger DLT is not monitored:** messages in `payment-events.DLT` are only logged; replay is manual
- **HS256 shared secret:** every service holds `JWT_SECRET`; production would use RS256 with a JWKS endpoint
- **Mock bank control port** is published on `127.0.0.1:8085` for the demos; a real bank adapter would not have it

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
| 1 | Happy path payment with valid JWT | 201 CAPTURED, ledger entry | ✅ `demo/01-*.sh`, passing |
| 2 | No/expired/tampered JWT | 401 at gateway | ✅ `demo/02-*.sh`, passing |
| 3 | USER reads other's payment; USER tries admin refund | 403 | ✅ `demo/03-*.sh`, passing |
| 4 | Retry same Idempotency-Key (sequential) | Same payment ID, one charge | ✅ `demo/04-*.sh`, passing |
| 5 | 20 concurrent requests, same key | Exactly one charge | ✅ `demo/05-*.sh`, passing |
| 6 | Same key, different payload | 409 Conflict | ✅ `demo/06-*.sh`, passing |
| 7 | Mock bank fails → requests | Circuit opens, fast 503s, recovery | ✅ `demo/07-*.sh`, passing |
| 8 | Mock bank 10s delay | Time limiter at 3s, bulkhead evidence | ✅ `demo/08-*.sh`, passing |
| 9 | Duplicate Kafka event | No duplicate ledger entry | ✅ `demo/09-*.sh`, passing |
| 10 | Kill after DB commit, before publish | Event arrives after restart (outbox) | ✅ `demo/10-*.sh`, passing |
| 11 | Burst 50 requests from one user | 429 rate limit | ✅ `demo/11-*.sh`, passing |

## API Contracts (Key Endpoints)

### Implemented (`auth-service` :8081)
- `POST /api/v1/auth/register` — public, creates user with `ROLE_USER`
- `POST /api/v1/auth/login` — public, returns JWT access token (15m) + refresh token (7d); `expiresIn` is the access token lifetime in seconds (900)
- `POST /api/v1/auth/refresh` — public, rotates refresh token with reuse detection
- `GET /actuator/health` — service health check

### Implemented (`payment-service` :8082)
- `POST /api/v1/payments` — `ROLE_USER`, `Idempotency-Key` header (UUID) required. 201 + `Location` on first call, 200 on replay. Bank decline is still 201 with `status: DECLINED` and `failureReason`; bank down is 503 `PAYMENT_GATEWAY_UNAVAILABLE`
- `GET /api/v1/payments/{id}` — owner or `ROLE_ADMIN`; anyone else gets 403
- `GET /api/v1/payments?page=&size=` — own payments (all for admin), newest first, `size` capped at 100, returned as `PageResponse`
- `POST /api/v1/payments/{id}/refunds` — `ROLE_ADMIN`, body `{amount, reason}`; 201 with `RefundResponse` (`paymentStatus`, `totalRefunded`)
- `GET /actuator/health` (public, includes the bank circuit state); `GET /actuator/circuitbreakers`, `/actuator/circuitbreakerevents` (ADMIN)
- `PaymentRequest` / `PaymentResponse` records match spec §3.7. `PaymentResponse` exposes only `maskedCard` (never `cardToken`, `userId` or `version`); build it with `PaymentResponse.from(payment)`
- Error codes: `IDEMPOTENCY_KEY_CONFLICT`, `IDEMPOTENCY_REQUEST_IN_PROGRESS` (+ `Retry-After`), `INVALID_STATE_TRANSITION`, `CONCURRENT_MODIFICATION` (409), `REFUND_AMOUNT_EXCEEDED` (422), `PAYMENT_NOT_FOUND` / `NOT_FOUND` (404), `METHOD_NOT_ALLOWED` (405), `ACCESS_DENIED` (403), `AUTHENTICATION_REQUIRED` (401), `VALIDATION_FAILED` / `MISSING_REQUIRED_HEADER` / `MALFORMED_REQUEST` / `INVALID_PARAMETER` (400), `PAYMENT_GATEWAY_UNAVAILABLE` (503), `INTERNAL_ERROR` (500)
- The JWT principal is the user's UUID string (from the `userId` claim); roles come from the `roles` claim

### Implemented (`ledger-service` :8083)
- `GET /api/v1/ledger/entries?paymentId=&page=&size=` — `ROLE_ADMIN` only; entries of one payment in order, or all entries paged (`size` 1–100), as `PageResponse<LedgerEntryResponse>`

### Implemented (`mock-bank-service` :8085, internal; control port on 127.0.0.1 in Docker)
- `POST /api/v1/bank/charges` — body `{paymentId, merchantOrderId, amount, currency, cardToken}`, response `{paymentId, approved, authorizationCode, declineReason}`. Idempotent per `paymentId` (a replay returns the first decision). A `cardToken` starting `tok_decline` is always declined. 503 `BANK_UNAVAILABLE` in DOWN mode
- `GET|PUT /api/v1/bank/admin/behavior` — read or set `{mode, delayMs}`; `POST /api/v1/bank/admin/reset` (204) clears decisions and counters

### Gateway (`api-gateway` :8080)
- Routes `/api/v1/auth/**` → auth (5 req/s, burst 10), `/api/v1/payments/**` → payment and `/api/v1/ledger/**` → ledger (10 req/s, burst 20)
- `/api/v1/admin/payment/circuitbreakers[/**]` and `.../circuitbreakerevents[/**]` → payment-service `/actuator/...` (rewritten), ADMIN only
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
