# Auth-Service Implementation Plan — v1

> **Version History**
> | Version | Date | Changes |
> |---------|------|---------|
> | v1 | 2026-09-07 | Initial plan — 6-phase incremental build |

## Goal

Build the auth-service — SentinelPay's identity provider — that issues signed JWT tokens (access + refresh) with multi-role RBAC, refresh token rotation with reuse detection, and defense-in-depth security.

## Phases

| Phase | Scope | Status |
|-------|-------|--------|
| 1 | Database foundation (Flyway V1–V4, JPA entities, repositories, application.yml) | 🔄 In progress |
| 2 | JWT & Security (JwtTokenProvider, JwtAuthenticationFilter, SecurityConfig) | ⏳ Pending |
| 3 | Business logic (AuthService, UserService, DTOs, exceptions, GlobalExceptionHandler) | ⏳ Pending |
| 4 | Controller + DataSeeder + TokenCleanupScheduler + Actuator | ⏳ Pending |
| 5 | Dockerfile | ⏳ Pending |
| 6 | Tests (unit + Testcontainers integration) | ⏳ Pending |

## Design Decisions

- **4-table RBAC** (users, roles, user_roles, refresh_tokens) — many-to-many roles with referential integrity
- **Flyway** for migrations, Hibernate `ddl-auto: validate` — schema owned by SQL, not JPA
- **SHA-256 hashed refresh tokens** in DB — never plaintext
- **Roles seeded in SQL migration** (V2) — system constants, not application data
- **Dependencies added incrementally** — only when the phase needs them
- **`@EnableScheduling` on `AuthServiceApplication`** — standard Spring Boot placement
- **`RegisterResponse` as separate DTO** — register does not auto-login

## Detailed Specification

See the full detailed plan in the working artifact (managed by AI assistant during implementation).
