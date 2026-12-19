# SentinelPay — Resilient & Secure Payment Processing Platform

SentinelPay is a robust proof-of-concept (POC) payment processing platform built with Java 21, Spring Boot 3.x, Spring Cloud, and Apache Kafka. The system demonstrates enterprise-grade payment design patterns including **idempotent request handling**, **fault-tolerant downstream execution (circuit breakers/bulkheads)**, **centralized Edge security & rate limiting**, and an **event-driven append-only transaction ledger**.

---

## 1. System Architecture

```mermaid
flowchart TD
    Client[Client / Postman] -->|HTTPS Requests| Edge[api-gateway :8080]
    
    subgraph "API Gateway Edge"
        Edge -->|Rate Limiter| RL[Redis RequestRateLimiter]
        Edge -->|Stateless JWT Validation| JWT[JWT Validator]
    end

    subgraph "Internal Trust Network (Docker Network)"
        Edge -->|Route: /api/v1/auth/**| Auth[auth-service :8081]
        Edge -->|Route: /api/v1/payments/**| Payment[payment-service :8082]
        Edge -->|Route: /api/v1/ledger/**| Ledger[ledger-service :8083]
        
        Payment -->|Resilience4j Wrapped Call| MockBank[mock-bank-service :8085]
        Payment -->|1. Idempotency Check & Persist| DB_Pay[(Postgres: sentinelpay_payment)]
        Payment -->|2. Transactional Outbox| Outbox[Outbox Table]
        
        Outbox -->|Kafka Event Publisher| Kafka[Apache Kafka]
        
        Kafka -->|Topic: payment-events| Ledger
        Ledger -->|Idempotent Consume & Append| DB_Ledger[(Postgres: sentinelpay_ledger)]
        
        Auth -->|Users & Refresh Tokens| DB_Auth[(Postgres: sentinelpay_auth)]
    end
    
    classDef service fill:#f9f,stroke:#333,stroke-width:2px;
    classDef database fill:#bbf,stroke:#333,stroke-width:2px;
    classDef edge fill:#ffd,stroke:#333,stroke-width:2px;
    
    class Auth,Payment,Ledger,MockBank service;
    class DB_Auth,DB_Pay,DB_Ledger database;
    class Edge edge;
```

---

## 2. Platform Modules

A multi-module Maven monorepo. Every module is implemented and tested:

| Module Name | Port | Responsibility | Storage | Status |
|---|---|---|---|---|
| [`common-lib`](./common-lib) | — | Shared DTOs (`ApiError`), the `PaymentEvent` Kafka contract, enums (`Role`), utilities (`TokenHashUtil`, `CardMaskingUtil`) | None | ✅ **Foundation Implemented** |
| [`auth-service`](./auth-service) | `8081` | Issues JWT pairs, 4-table RBAC (`users`, `roles`, `user_roles`, `refresh_tokens`), refresh token rotation with reuse detection, scheduled token cleanup | PostgreSQL (`sentinelpay_auth`) | ✅ **Implemented**, unit tests for login and error mapping |
| [`payment-service`](./payment-service) | `8082` | Payment processing, DB-enforced idempotency, Resilience4j bank call wrapper, transactional outbox publishing | PostgreSQL (`sentinelpay_payment`) | ✅ **Implemented**: payment and refund endpoints, idempotency race-tested on PostgreSQL, Resilience4j around the bank call, partial refunds, transactional outbox relay to Kafka |
| [`ledger-service`](./ledger-service) | `8083` | Kafka consumer, deduplication via event UUID, append-only transaction ledger, admin read API | PostgreSQL (`sentinelpay_ledger`) | ✅ **Implemented**: idempotent consumer, dead-letter topic, append-only in 3 layers, tested on real Kafka + PostgreSQL |
| [`api-gateway`](./api-gateway) | `8080` | Spring Cloud Gateway edge router, Redis rate limiting, correlation ID injection, edge JWT verification | Redis (rate-limit counters) | ✅ **Implemented**: role matrix, per-user rate limits, standard error bodies, tested with Redis |
| [`mock-bank-service`](./mock-bank-service) | `8085` | Simulates a banking gateway with configurable behaviors (Success, Decline, Latency/Delay, 5xx outages), idempotent per payment | In-memory | ✅ **Implemented** |

---

## 3. Repository & Documentation Structure

SentinelPay follows a colocated documentation pattern:
- **Root `docs/`**: Reserved strictly for system-wide, cross-cutting documentation (e.g., [`docs/specifications/`](./docs/specifications) for project requirements and [`docs/adr/`](./docs/adr) for global Architecture Decision Records).
- **Service Modules (`<service>/docs/` & `<service>/README.md`)**: Each microservice hosts its own operational guide, API specifications, and service-specific design docs (e.g., [`auth-service/README.md`](./auth-service/README.md) and [`auth-service/docs/`](./auth-service/docs/)).
- **Shared Libraries (`common-lib/README.md`)**: Documents contracts and utilities consumed across modules ([`common-lib/README.md`](./common-lib/README.md)).

```
sentinelpay-poc/
├── pom.xml                    # Parent POM (BOM management)
├── Dockerfile                 # One multi-stage build for every service (MODULE build arg)
├── docker-compose.yml         # Full stack; only the gateway (8080) is published
├── docker-compose.dev.yml     # Publishes infra ports for running services from an IDE
├── docs/                      # Global / cross-cutting system documentation
│   ├── specifications/        # Assignment specifications & requirements
│   └── adr/                   # Architecture Decision Records 0001-0004
├── common-lib/                # [Implemented] Shared contracts & utilities
│   └── README.md              # Library contracts & exported packages
├── auth-service/              # [Implemented] JWT auth + user management
│   ├── README.md              # Service documentation & API quickstart
│   └── docs/                  # Service-specific implementation plans & specs
├── payment-service/           # [Implemented] Payment processing (core)
│   └── README.md              # Schema, state machine, DTOs, security, progress
├── ledger-service/            # [Implemented] Append-only ledger, Kafka consumer
│   └── README.md
├── api-gateway/               # [Implemented] Edge routing, JWT, rate limiting
│   └── README.md
├── mock-bank-service/         # [Implemented] Configurable bank stub
│   └── README.md
└── demo/                      # [Implemented] Scripts for the 11 scenarios + requests.http
```

---

## 4. Key Architectural Pillars

### 4.1 Zero Double Charges (Idempotency)
- **API boundary**: `POST /payments` requires an `Idempotency-Key` (UUID). The payment row and the key row are inserted in one transaction before the bank is called; the key's primary key lets exactly one concurrent request win, and the others replay its result (or get `409 IDEMPOTENCY_REQUEST_IN_PROGRESS` while it is still running). A different payload with the same key gets `409 IDEMPOTENCY_KEY_CONFLICT`. See [ADR 0001](./docs/adr/0001-idempotency-key-storage-and-races.md).
- **Consumer boundary**: `ledger_entries.event_id` is unique and rows are written with `INSERT ... ON CONFLICT (event_id) DO NOTHING`, so a redelivered Kafka event inserts nothing. See [ADR 0003](./docs/adr/0003-kafka-partitioning-and-ordering.md).
- **Transactional outbox**: the event is written to an `outbox` table in the same transaction as the payment change; a relay sends it to Kafka (key = paymentId) and marks it published only after Kafka's ack. A crash can cause a re-send, never a lost event. See [ADR 0004](./docs/adr/0004-transactional-outbox.md).

### 4.2 Downstream Fault Tolerance (Resilience)
Retry → CircuitBreaker → Bulkhead → TimeLimiter → HTTP call (Resilience4j, [ADR 0002](./docs/adr/0002-circuit-breaker-and-behaviour-when-open.md)):
- **Circuit breaker**: opens when 50% of the last 10 calls failed (at least 5), stays open 10s, then lets 3 trial calls through. While open, payments fail in milliseconds with `503 PAYMENT_GATEWAY_UNAVAILABLE` and are recorded as FAILED; the bank is not called.
- **Time limiter**: each bank call is cut off after 3 seconds.
- **Bulkhead**: at most 10 concurrent bank calls; extra requests get a fast 503 instead of waiting on a thread.
- **Retry**: up to 3 attempts for 5xx and connection errors only. **Never** a decline, never a timeout. Safe because the bank is idempotent per paymentId.
- **Visibility**: circuit state on payment-service Actuator, exposed to admins at `GET /api/v1/admin/payment/circuitbreakers` through the gateway.

### 4.3 Defense-in-Depth Security
- Centralized token checking and rate-limiting at the `api-gateway` level. In Docker only the gateway is published; the other services, PostgreSQL, Kafka and Redis are internal.
- Spring Security verification is repeated locally inside `payment-service` and `ledger-service` to enforce role checking (`ROLE_USER` vs. `ROLE_ADMIN`) at the endpoint/method level.
- Sensitive payment data (PAN/Card Numbers) is masked (`**** **** **** 1234`) in log output, responses, and database entries using tokenized references.

---

## 5. Run & Build Instructions

### Prerequisites
- **Docker & Docker Compose** (for the full stack and the integration tests)
- **Java 21** and **Maven 3.9+** (or the included `./mvnw`) to build and test locally
- `curl`, `jq` and `openssl` for the demo scripts

### Option A: the whole platform in Docker (one command)
```bash
cp .env.example .env          # set JWT_SECRET (at least 32 bytes) and DB_PASSWORD
docker compose up --build     # builds every service image, then starts 9 containers
```
The gateway is on `http://localhost:8080` once `sentinelpay-gateway` is healthy. Nothing else is published, except the mock bank's control port on `127.0.0.1:8085` for the demo scripts. Every service logs JSON lines with the correlation ID (`json-logs` profile).

Seeded users: `user` / `User@123456` (`ROLE_USER`) and `admin` / `Admin@123456` (`ROLE_ADMIN`, `ROLE_USER`).

```bash
./demo/run-all.sh             # runs the 11 scenarios and checks each one
```

### Option B: services from Maven or an IDE
```bash
# Infrastructure only, with its ports published (dev override)
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d postgres redis kafka

./mvnw clean install          # builds everything and runs the tests (needs Docker for Testcontainers)

# Each in its own terminal; export JWT_SECRET (same value everywhere) and DB_PASSWORD first
./mvnw -pl auth-service spring-boot:run
./mvnw -pl mock-bank-service spring-boot:run   # MOCK_BANK_MODE=SUCCESS|DECLINE|SLOW|DOWN
./mvnw -pl payment-service spring-boot:run     # BANK_BASE_URL defaults to http://localhost:8085
./mvnw -pl ledger-service spring-boot:run      # KAFKA_BOOTSTRAP_SERVERS defaults to localhost:9092
./mvnw -pl api-gateway spring-boot:run         # entry point on :8080, needs Redis
```

---

## 6. Testing & Verification

### 6.1 Calling the API

[`demo/requests.http`](./demo/requests.http) has every endpoint (IntelliJ HTTP client or VS Code REST Client). A first payment through the gateway:

```bash
TOKEN=$(curl -s -X POST http://localhost:8080/api/v1/auth/login -H 'Content-Type: application/json' \
  -d '{"username":"user","password":"User@123456"}' | jq -r .accessToken)

curl -s -X POST http://localhost:8080/api/v1/payments \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $(uuidgen)" -H 'Content-Type: application/json' \
  -d '{"merchantOrderId":"ORD-1","amount":249.99,"currency":"USD",
       "paymentMethod":{"type":"CARD","cardToken":"tok_visa_4242","last4":"4242","brand":"VISA"}}'
```

### 6.2 Automated tests

```bash
./mvnw test
```

| Module | Tests |
|---|---|
| `common-lib` | `ApiErrorTest`, `RoleTest`, `CardMaskingUtilTest`, `PaymentEventTest` |
| `payment-service` | Unit: state machine, entity, idempotency key, JWT, 401/403 matrix, bank client, `PaymentService`, controller, cleanup job, Resilience4j wrapper (CLOSED → OPEN → HALF_OPEN → CLOSED, no retry on declines or timeouts, bulkhead cap), outbox relay. Integration (Testcontainers): happy path, sequential replay, payload conflict, **20 concurrent requests with one Idempotency-Key → exactly one bank charge**, refund cap, circuit breaker and 3s time limit over HTTP, outbox → real Kafka including a row left by a crash |
| `auth-service` | `GlobalExceptionHandlerTest` (404, 405, 400 instead of 500), `AuthServiceTest` (`expiresIn` is the access token lifetime) |
| `mock-bank-service` | `BankSimulatorTest` (modes, decline token, replay per payment, 20-thread race → one decision), `MockBankApiTest` |
| `ledger-service` | Unit `LedgerServiceTest`. Integration (Testcontainers PostgreSQL + Kafka): charge and refund entries, **duplicate event → one ledger row**, poison message → dead-letter topic while the consumer keeps going, UPDATE/DELETE blocked by the DB trigger, admin-only read API |
| `api-gateway` | Integration (Testcontainers Redis + stub services): 401 for missing/tampered/expired tokens, 403 matrix, correlation ID propagation, down service 503, unknown path 404, admin circuit-breaker route, **burst of 50 requests → 429 `RATE_LIMIT_EXCEEDED`** |

153 tests in total, all passing.

The integration tests need Docker running.

### 6.3 End-to-end demo scenarios

Each scenario has a script in [`demo/`](./demo) that checks its outcome and prints PASS or FAIL; `./demo/run-all.sh` runs all 11 against the Docker stack.

| # | Scenario | Script |
|---|---|---|
| 1 | Happy path: `201 CAPTURED`, one ledger entry | `01-happy-path.sh` |
| 2 | No, expired or tampered JWT: `401` at the gateway | `02-jwt-rejected.sh` |
| 3 | USER reads another user's payment or tries a refund: `403` | `03-role-matrix.sh` |
| 4 | Same Idempotency-Key three times: one payment, one charge, one ledger entry | `04-idempotent-retry.sh` |
| 5 | 20 concurrent requests, same key: exactly one charge | `05-concurrent-same-key.sh` |
| 6 | Same key, different payload: `409` | `06-key-conflict.sh` |
| 7 | Bank down: circuit opens, fast 503s, then HALF_OPEN → CLOSED | `07-circuit-breaker.sh` |
| 8 | Bank 10s slow: cut at 3s, bulkhead caps concurrent bank calls at 10 | `08-time-limiter-bulkhead.sh` |
| 9 | Duplicate Kafka event: still one ledger entry | `09-duplicate-kafka-event.sh` |
| 10 | Service killed after commit, before publish: event arrives after restart | `10-outbox-crash-recovery.sh` |
| 11 | Burst of 50 requests from one user: `429` | `11-rate-limit.sh` |

Design decisions are in [`docs/adr/`](./docs/adr).

---

## 7. Known Limitations

- **Mock Bank Configuration**: Changes to mock bank behaviors are configured via properties/environment variables and are meant for testing scenario environments.
- **Stateless Verification**: JWT validation currently relies on shared symmetric keys (HS256) distributed via environment variables. In an enterprise production deployment, RS256/ES256 asymmetric keys with a JWKS endpoint would be used.
- **Open circuit rejects**: a payment refused while the circuit is open is FAILED, not queued for a later retry (ADR 0002).
- **Outbox retention and DLT**: published outbox rows are kept, and dead-lettered events are only logged; replay is manual.
- See the "Known Gaps" section of [`CLAUDE.md`](./CLAUDE.md) for the full list.
