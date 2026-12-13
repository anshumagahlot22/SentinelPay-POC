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
| `common-lib` | — | Shared DTOs (`ApiError`), enums (`Role`), utilities (`TokenHashUtil`, `CardMaskingUtil`) | — | ✅ Implemented (Foundation, tested) |
| `auth-service` | 8081 | JWT issuance (login/register/refresh), user/role management, token cleanup | PostgreSQL (`sentinelpay_auth`) | ✅ Implemented (API & DB). ⚠️ No tests, no Dockerfile |
| `payment-service` | 8082 | Payment processing, idempotency, circuit breaker, outbox publishing | PostgreSQL (`sentinelpay_payment`) | 🟡 In progress: schema, entities, state machine, DTOs, error handling, JWT security done. **No endpoints / business logic yet** |
| `ledger-service` | 8083 | Kafka consumer, append-only transaction ledger, read API | PostgreSQL (`sentinelpay_ledger`) | 📋 Planned |
| `api-gateway` | 8080 | Spring Cloud Gateway — JWT validation, rate limiting (Redis), routing, correlation IDs | — | 📋 Planned |
| `mock-bank-service` | 8085 | Configurable mock bank (success/decline/slow/down) | — | 📋 Planned |

### Database Model (auth-service — 4-table RBAC)

- `users` — identity (UUID PK, username, email, password_hash, enabled)
- `roles` — role definitions (UUID PK, name UNIQUE, description) — seeded via Flyway migration V2
- `user_roles` — join table (composite PK: user_id, role_id)
- `refresh_tokens` — session management (token stored as SHA-256 hash, not plaintext; with revocation flag and expiry)

### Database Model (payment-service — Flyway V1–V6)

- `payments` — UUID PK, user_id, amount `NUMERIC(19,4)`, currency, status (enum as STRING), card_token, masked_card, correlation_id, merchant_order_id (V4, indexed), description (V4), brand (V4), failure_reason (V5), `version` (`@Version` optimistic lock), audit columns
- `idempotency_keys` — idempotency_key UUID PK (its uniqueness is the exactly-once guarantee), payment_id (NOT NULL, FK → payments; the payment row is inserted first in the same transaction), payload_hash (SHA-256), status (`IdempotencyStatus`: `PENDING | COMPLETED | FAILED`, CHECK constraint, V6), expires_at (V6, indexed; created_at + 24h TTL)
- `outbox` — BIGSERIAL id, event_type, JSONB payload, processed flag (partial index on unprocessed rows)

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
CREATED ──► AUTHORIZED ──► CAPTURED ──► REFUNDED
  │  │           │
  │  ▼           ▼
  │ DECLINED   FAILED
  ▼
FAILED
```
- Allowed: `CREATED → AUTHORIZED | DECLINED | FAILED`, `AUTHORIZED → CAPTURED | FAILED`, `CAPTURED → REFUNDED`. DECLINED, FAILED and REFUNDED are terminal
- The mock bank approves and captures in one call, so on approval the service runs `authorize()` then `capture()`
- `PaymentStatusTest` asserts the full 6x6 transition matrix
- Rules live in `PaymentStatus.canTransitionTo(...)`. Every `Payment` status method (`authorize`, `capture`, `decline(reason)`, `fail(reason)`, `refund`) goes through the private `Payment.transitionTo(...)`, which throws `InvalidStateTransitionException` (→ 409 `INVALID_STATE_TRANSITION`) on an illegal move
- `decline(reason)` / `fail(reason)` store `failureReason` (exposed in `PaymentResponse`)
- `DECLINED`: Bank rejected — **never retry**
- `FAILED`: Internal error (timeout, circuit breaker) — may be retryable
- `REFUNDED`: Only from `CAPTURED`, admin-only, partial refunds allowed
- Ledger entries are **append-only** — no updates or deletes, enforced at code level

### Security
- JWT validated at API gateway AND at each downstream service (defense in depth)
- Roles: `ROLE_USER` (create payments, view own), `ROLE_ADMIN` (view all, refund, query ledger)
- Secrets via environment variables: `JWT_SECRET`, `DB_PASSWORD`, etc. — never hardcoded
- Refresh tokens stored as SHA-256 hashes in DB (rotation with reuse detection)
- BCrypt password hashing (strength 12)
- Pre-seeded test accounts: `admin` (`Admin@123456`) and `user` (`User@123456`)

### Kafka
- Topic: `payment-events`
- Partition key: `paymentId` (ordering per payment)
- Consumer idempotency via `eventId` (unique constraint / processed-event table)
- DLQ for poison messages after N retries
- Transactional outbox pattern for crash-safe publishing

### Idempotency (CORE)
- `POST /payments` requires `Idempotency-Key` header (UUID)
- Same key + same payload → return original result (no re-charge)
- Same key + different payload → 409 Conflict
- Concurrent same key → exactly one charge (DB-level locking)
- Keys persisted with TTL/cleanup strategy

### Resilience (Resilience4j wrapping bank gateway call)
- Circuit breaker: opens after configurable failure rate
- Time limiter: 3s timeout on bank calls
- Retry: transient errors only, NEVER retry declines
- Bulkhead: cap concurrent bank calls
- States exposed via Actuator: CLOSED → OPEN → HALF_OPEN → CLOSED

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
- `common-lib`: `ApiErrorTest`, `RoleTest`, `CardMaskingUtilTest`
- `payment-service`: `PaymentStatusTest` (full transition matrix), `PaymentTest` (entity transitions, no card-token leak), `IdempotencyKeyTest` (TTL, payload match), `JwtTokenValidatorTest`, `SecurityConfigTest` (401/403 matrix)
- `auth-service`: none yet
- Not yet written: Testcontainers integration tests and the idempotency concurrency test (a hard requirement)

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

# 4. Run payment-service (only /actuator/health is useful until endpoints exist)
#    JWT_SECRET must be identical for auth-service and payment-service
./mvnw -pl payment-service spring-boot:run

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
│   └── README.md              # Library contracts & exported packages
├── auth-service/              # [Implemented] JWT auth + user management
│   ├── README.md              # Service documentation & API quickstart
│   └── docs/                  # Service-specific implementation plans & specs
├── payment-service/           # [In progress] Payment processing (core)
│   ├── README.md              # Schema, state machine, DTOs, security, progress table
│   └── src/main/java/com/sentinelpay/payment/
│       ├── entity/  enums/  repository/   # Payment, IdempotencyKey, Outbox, PaymentStatus, IdempotencyStatus
│       ├── dto/                           # PaymentRequest, PaymentResponse, RefundResponse
│       ├── exception/                     # GlobalExceptionHandler + domain exceptions
│       └── security/                      # SecurityConfig, JWT filter/validator, CorrelationIdFilter
├── ledger-service/            # [Planned] Event-sourced ledger
├── api-gateway/               # [Planned] Edge routing + security
├── mock-bank-service/         # [Planned] Configurable bank stub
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

- **Hardcoded secret fallback:** `jwt.secret: ${JWT_SECRET:my-super-secret...}` in both `auth-service` and `payment-service` `application.yml`. This violates "nothing hardcoded"; remove the default before submission
- **Idempotency cleanup jobs not built yet:** `IdempotencyKeyRepository.deleteExpired(now)` (TTL) and `findStaleByStatusAndCreatedAtBefore(PENDING, cutoff)` (crash recovery) exist, but no `@Scheduled` job calls them yet
- **`RefundResponse`** still exposes `userId`; `RefundRequest` doesn't exist yet
- **Unknown routes in payment-service** likely return 500 instead of 404 (the catch-all `Exception` handler would catch `NoResourceFoundException`; not tested)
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
| 2 | No/expired/tampered JWT | 401 at gateway | 📋 Planned |
| 3 | USER reads other's payment; USER tries admin refund | 403 | 📋 Planned |
| 4 | Retry same Idempotency-Key (sequential) | Same payment ID, one charge | 📋 Planned |
| 5 | 20 concurrent requests, same key | Exactly one charge | 📋 Planned |
| 6 | Same key, different payload | 409 Conflict | 📋 Planned |
| 7 | Mock bank fails → requests | Circuit opens, fast 503s, recovery | 📋 Planned |
| 8 | Mock bank 10s delay | Time limiter at 3s, bulkhead evidence | 📋 Planned |
| 9 | Duplicate Kafka event | No duplicate ledger entry | 📋 Planned |
| 10 | Kill after DB commit, before publish | Event arrives after restart (outbox) | 📋 Planned |
| 11 | Burst 50 requests from one user | 429 rate limit | 📋 Planned |

## API Contracts (Key Endpoints)

### Implemented (`auth-service` :8081)
- `POST /api/v1/auth/register` — public, creates user with `ROLE_USER`
- `POST /api/v1/auth/login` — public, returns JWT access token (15m) + refresh token (7d)
- `POST /api/v1/auth/refresh` — public, rotates refresh token with reuse detection
- `GET /actuator/health` — service health check

### `payment-service` (:8082): security, DTOs and error handling in place, no endpoints yet
- `GET /actuator/health`: the only working endpoint
- `PaymentRequest` / `PaymentResponse` records match spec §3.7. `PaymentResponse` exposes only `maskedCard` (never `cardToken`, `userId` or `version`); build it with `PaymentResponse.from(payment)`
- Error codes: `IDEMPOTENCY_KEY_CONFLICT` (409), `INVALID_STATE_TRANSITION` (409), `PAYMENT_NOT_FOUND` (404), `ACCESS_DENIED` (403), `AUTHENTICATION_REQUIRED` (401), `VALIDATION_FAILED` / `MISSING_REQUIRED_HEADER` / `MALFORMED_REQUEST` (400), `INTERNAL_ERROR` (500)
- The JWT principal is the user's UUID string (from the `userId` claim); roles come from the `roles` claim

### Planned Downstream Endpoints
- `POST /api/v1/payments` — requires `Idempotency-Key` header + Bearer JWT
- `POST /api/v1/payments/{id}/refunds` — ADMIN only
- `GET /api/v1/ledger/entries?paymentId=...` — payment history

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
