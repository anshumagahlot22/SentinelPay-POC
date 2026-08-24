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

| Module Name | Default Port | Responsibility | Storage |
|---|---|---|---|
| [`api-gateway`](./api-gateway) | `8080` | Spring Cloud Gateway edge router, Redis-backed rate limiting, correlation ID injection, edge JWT check | None |
| [`auth-service`](./auth-service) | `8081` | Issues stateful/stateless JWT pairs, manages users & roles (4-table RBAC model), supports refresh token rotation | PostgreSQL (`sentinelpay_auth`) |
| [`payment-service`](./payment-service) | `8082` | Processes payments, enforces API-level idempotency via DB locks, wraps calls to bank with Resilience4j (Circuit Breaker, Time Limiter, Bulkhead, Retry), stores transactional outbox | PostgreSQL (`sentinelpay_payment`) |
| [`ledger-service`](./ledger-service) | `8083` | Consumes payment events from Kafka idempotently (deduplicates via event UUID), writes append-only ledger entries, exposes read API | PostgreSQL (`sentinelpay_ledger`) |
| [`mock-bank-service`](./mock-bank-service) | `8085` | Simulates a banking gateway with configurable behaviors (Success, Decline, Latency/Delay, 5xx outages) | None |
| [`common-lib`](./common-lib) | — | Shared maven dependency containing shared DTO records, domain exceptions, enums (`Role`, `PaymentStatus`), and card masking utilities | None |

---

## 3. Key Architectural Pillars

### 3.1 Zero Double Charges (Idempotency)
- **API Boundary**: `POST /payments` requires an `Idempotency-Key` (UUID). The platform guarantees that concurrent or repeated submissions with the same key and payload execute the charge exactly once using database constraints and pessimistic/optimistic locking. Conflicting payloads with the same key return `409 Conflict`.
- **Consumer Boundary**: `ledger-service` tracks processed `eventId` entries in a dedicated deduplication table. Duplicate Kafka messages are acknowledged but discarded before writing to the append-only ledger.
- **Transactional Outbox Pattern**: Assures that events are safely persisted to the database in the same transaction as the payment record, and then dispatched to Kafka asynchronously by an outbox publisher. This prevents event loss due to runtime crashes.

### 3.2 Downstream Fault Tolerance (Resilience)
- **Circuit Breaker**: Detects downstream mock bank outages and shifts to `OPEN` state, immediately failing with a standard `503 Service Unavailable` API error to protect resources.
- **Time Limiter**: Terminates any downstream bank calls taking longer than `3 seconds` to avoid thread exhaustion.
- **Bulkhead**: Limits concurrent request threads allocated for mock bank calls.
- **Retry**: Safely retries transient network/5xx gateway issues, but **never** retries declines.

### 3.3 Defense-in-Depth Security
- Centralized token checking and rate-limiting at the `api-gateway` level.
- Spring Security verification is repeated locally inside `payment-service` and `ledger-service` to enforce role checking (`ROLE_USER` vs. `ROLE_ADMIN`) at the endpoint/method level.
- Sensitive payment data (PAN/Card Numbers) is masked (`**** **** **** 1234`) in log output, responses, and database entries using tokenized references.

---

## 4. Run & Build Instructions

### Prerequisites
- **Java 21**
- **Maven 3.9+**
- **Docker & Docker Compose**

### Build the Monorepo
```bash
./mvnw clean install
```

### Spin up the Docker Compose Stack
```bash
docker-compose up --build
```
This single command orchestrates the entire platform:
- Gateway, Auth, Payment, Ledger, and Mock Bank services.
- Kafka, Zookeeper, Redis, and PostgreSQL instances.

---

## 5. Verification & Demos

The platform includes automated verification scripts located in the `demo/` folder testing:
1. Happy path payment with valid JWT
2. Expired or tampered JWT rejection at edge (401)
3. Role authorization checks on restricted endpoints (403)
4. Sequential idempotency key retries
5. Concurrent idempotency key racing
6. Idempotency key payload conflicts (409)
7. Circuit Breaker transitions (`CLOSED` -> `OPEN` -> `HALF_OPEN` -> `CLOSED`)
8. Time limiter timeout enforcement
9. Kafka event consumer deduplication
10. Transactional outbox recovery after server crash
11. Gateway rate limiting burst triggers (429)

Please refer to the [**GEMINI.md**](./GEMINI.md) or [**CLAUDE.md**](./CLAUDE.md) instructions for execution details on these scenarios.

---

## 6. Known Limitations

- **Mock Bank Configuration**: Changes to mock bank behaviors are configured via properties/environment variables and are meant for testing scenario environments.
- **Stateless Verification**: JWT validation relies on shared symmetric keys (HS256) distributed via environment variables. In a large enterprise system, RS256/ES256 asymmetric keys with a JWKS endpoint would be preferred.
