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

## 2. Platform Modules & Current Progress

The platform is designed as a multi-module Maven monorepo. Current implementation status:

| Module Name | Port | Responsibility | Storage | Status |
|---|---|---|---|---|
| [`common-lib`](./common-lib) | — | Shared DTOs (`ApiError`), the `PaymentEvent` Kafka contract, enums (`Role`), utilities (`TokenHashUtil`, `CardMaskingUtil`) | None | ✅ **Foundation Implemented** |
| [`auth-service`](./auth-service) | `8081` | Issues JWT pairs, 4-table RBAC (`users`, `roles`, `user_roles`, `refresh_tokens`), refresh token rotation with reuse detection, scheduled token cleanup | PostgreSQL (`sentinelpay_auth`) | ✅ **Implemented (API & DB)**, error-handler tests; Dockerfile pending |
| [`payment-service`](./payment-service) | `8082` | Payment processing, DB-enforced idempotency, Resilience4j bank call wrapper, transactional outbox publishing | PostgreSQL (`sentinelpay_payment`) | 🟡 **Core flow done**: payment and refund endpoints, idempotency race-tested on PostgreSQL, bank client, partial refunds, outbox writes. Kafka publisher and Resilience4j next |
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
│   └── README.md              # Schema, state machine, DTOs, security, progress
├── ledger-service/            # [Implemented] Append-only ledger, Kafka consumer
│   └── README.md
├── api-gateway/               # [Implemented] Edge routing, JWT, rate limiting
│   └── README.md
├── mock-bank-service/         # [Implemented] Configurable bank stub
│   └── README.md
└── demo/                      # [Planned] Demo scripts for 11 required scenarios
```

---

## 4. Key Architectural Pillars

### 4.1 Zero Double Charges (Idempotency)
- **API Boundary**: `POST /payments` requires an `Idempotency-Key` (UUID). The platform guarantees that concurrent or repeated submissions with the same key and payload execute the charge exactly once using database constraints and pessimistic/optimistic locking. Conflicting payloads with the same key return `409 Conflict`.
- **Consumer Boundary**: `ledger-service` tracks processed `eventId` entries in a dedicated deduplication table. Duplicate Kafka messages are acknowledged but discarded before writing to the append-only ledger.
- **Transactional Outbox Pattern**: Assures that events are safely persisted to the database in the same transaction as the payment record, and then dispatched to Kafka asynchronously by an outbox publisher. This prevents event loss due to runtime crashes.

### 4.2 Downstream Fault Tolerance (Resilience)
- **Circuit Breaker**: Detects downstream mock bank outages and shifts to `OPEN` state, immediately failing with a standard `503 Service Unavailable` API error to protect resources.
- **Time Limiter**: Terminates any downstream bank calls taking longer than `3 seconds` to avoid thread exhaustion.
- **Bulkhead**: Limits concurrent request threads allocated for mock bank calls.
- **Retry**: Safely retries transient network/5xx gateway issues, but **never** retries declines.

### 4.3 Defense-in-Depth Security
- Centralized token checking and rate-limiting at the `api-gateway` level.
- Spring Security verification is repeated locally inside `payment-service` and `ledger-service` to enforce role checking (`ROLE_USER` vs. `ROLE_ADMIN`) at the endpoint/method level.
- Sensitive payment data (PAN/Card Numbers) is masked (`**** **** **** 1234`) in log output, responses, and database entries using tokenized references.

---

## 5. Run & Build Instructions

### Prerequisites
- **Java 21**
- **Maven 3.9+** (or use included `./mvnw` / `mvnw.cmd`)
- **Docker & Docker Compose**

### Step 1: Start Infrastructure (PostgreSQL, Redis, Kafka, Zookeeper)
Start the backing infrastructure containers via Docker Compose:
```bash
docker-compose up -d
```
This spins up:
- **PostgreSQL 16** (`localhost:5432`): Automatically executes `docker/postgres/init-databases.sql` to initialize `sentinelpay_auth`, `sentinelpay_payment`, and `sentinelpay_ledger`.
- **Redis 7** (`localhost:6379`): Cache and rate limiter store.
- **Apache Kafka & Zookeeper** (`localhost:9092` / `localhost:2181`): Distributed event broker.

### Step 2: Build the Implemented Modules
Build every module (this also runs all tests; the integration tests need Docker):
```bash
# Linux / macOS
./mvnw clean install

# Windows (PowerShell / CMD)
.\mvnw.cmd clean install
```

### Step 3: Run `auth-service`
Run the authentication service locally:
```bash
# Linux / macOS
./mvnw -pl auth-service spring-boot:run

# Windows (PowerShell / CMD)
.\mvnw.cmd -pl auth-service spring-boot:run
```
*(Alternatively, run `com.sentinelpay.auth.AuthServiceApplication` directly from your IDE).*

### Step 4 (optional): Run `payment-service`
```bash
./mvnw -pl payment-service spring-boot:run
```
`JWT_SECRET` and `DB_PASSWORD` have no defaults; copy the names from [`.env.example`](./.env.example). `JWT_SECRET` must have the same value in every service. See [`payment-service/README.md`](./payment-service/README.md) for the API.

### Step 5 (optional): Run the mock bank, the ledger and the gateway
```bash
./mvnw -pl mock-bank-service spring-boot:run   # MOCK_BANK_MODE=SUCCESS|DECLINE|SLOW|DOWN
./mvnw -pl ledger-service spring-boot:run      # consumes payment-events from localhost:9092
./mvnw -pl api-gateway spring-boot:run         # entry point on :8080, needs Redis
```
Then call everything through `http://localhost:8080`. The payment-service writes events to its outbox table; the publisher that sends them to Kafka (and so to the ledger) comes next.

> [!NOTE]
> Once all microservices and their respective Dockerfiles are implemented, `docker-compose up --build` will orchestrate both infrastructure and application containers in a unified Docker network.

---

## 6. Testing & Verification

### 6.1 Currently Available APIs (`auth-service` on port `8081`)

On startup, Flyway applies database migrations V1–V4 and `DataSeeder` seeds test users:
- **Admin**: `admin` / `Admin@123456` (`ROLE_ADMIN`, `ROLE_USER`)
- **Standard User**: `user` / `User@123456` (`ROLE_USER`)

#### Health Check
```bash
curl http://localhost:8081/actuator/health
# Response: {"status":"UP"}
```

#### User Login
```bash
curl -X POST http://localhost:8081/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"username": "user", "password": "User@123456"}'
```

#### User Registration
```bash
curl -X POST http://localhost:8081/api/v1/auth/register \
  -H "Content-Type: application/json" \
  -d '{"username": "alice", "email": "alice@example.com", "password": "Password@123"}'
```

#### Refresh Token Rotation
```bash
curl -X POST http://localhost:8081/api/v1/auth/refresh \
  -H "Content-Type: application/json" \
  -d '{"refreshToken": "<YOUR_REFRESH_TOKEN>"}'
```

### 6.2 Automated Tests Available Today

```bash
./mvnw test
```

| Module | Tests |
|---|---|
| `common-lib` | `ApiErrorTest`, `RoleTest`, `CardMaskingUtilTest`, `PaymentEventTest` |
| `payment-service` | Unit: state machine, entity, idempotency key, JWT, 401/403 matrix, bank client, `PaymentService`, controller, cleanup job. Integration (Testcontainers PostgreSQL): happy path, sequential replay, payload conflict, **20 concurrent requests with one Idempotency-Key → exactly one bank charge**, refund cap |
| `auth-service` | `GlobalExceptionHandlerTest`: unknown path 404, wrong method 405, broken JSON 400 |
| `mock-bank-service` | `BankSimulatorTest` (modes, decline token, replay per payment, 20-thread race → one decision), `MockBankApiTest` |
| `ledger-service` | Unit `LedgerServiceTest`. Integration (Testcontainers PostgreSQL + Kafka): charge and refund entries, **duplicate event → one ledger row**, poison message → dead-letter topic while the consumer keeps going, UPDATE/DELETE blocked by the DB trigger, admin-only read API |
| `api-gateway` | Integration (Testcontainers Redis + stub services): 401 for missing/tampered/expired tokens, 403 matrix, correlation ID propagation, down service 503, unknown path 404, **burst of 50 requests → 429 `RATE_LIMIT_EXCEEDED`** |

134 tests in total, all passing.

The integration tests need Docker running.

### 6.3 Planned End-to-End Demo Scenarios (11 Scenarios)

Automated scripts under `demo/` and Architecture Decision Records under `docs/adr/` are scheduled for implementation alongside the downstream microservices:

1. Happy path payment with valid JWT (`201 CAPTURED`, ledger entry)
2. No/expired/tampered JWT rejected at edge (`401 Unauthorized`)
3. Role authorization matrix (`403 Forbidden` on admin-only actions)
4. Sequential Idempotency-Key retries (exact same payment ID, zero double charges)
5. 20 concurrent requests with same key (exactly one charge)
6. Same key with conflicting payload (`409 Conflict`)
7. Mock bank outages triggering Circuit Breaker (`CLOSED` → `OPEN` → `HALF_OPEN` → `CLOSED`)
8. Mock bank delay triggering Time Limiter (3s timeout) and Bulkhead isolation
9. Duplicate Kafka event deduplication in ledger consumer
10. Transactional Outbox recovery after server crash
11. Gateway rate limiting burst triggers (`429 Too Many Requests`)

---

## 7. Known Limitations

- **Mock Bank Configuration**: Changes to mock bank behaviors are configured via properties/environment variables and are meant for testing scenario environments.
- **Stateless Verification**: JWT validation currently relies on shared symmetric keys (HS256) distributed via environment variables. In an enterprise production deployment, RS256/ES256 asymmetric keys with a JWKS endpoint would be used.
- **Work in progress**: the outbox → Kafka publisher, Resilience4j, Dockerfiles and the full-stack compose file are not built yet. See the "Known Gaps" section of [`CLAUDE.md`](./CLAUDE.md) for the full list.
