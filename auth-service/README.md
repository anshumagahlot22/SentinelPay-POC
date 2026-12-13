# SentinelPay — Auth Service

The `auth-service` acts as SentinelPay's identity and authentication provider. It is responsible for user registration, multi-role RBAC authorization, issuing signed JWT access tokens, and securely managing refresh token rotation with reuse detection.

---

## 1. Overview & Key Specifications

- **Default Port**: `8081`
- **Database**: PostgreSQL (`sentinelpay_auth`) via Flyway migrations (`ddl-auto: validate`)
- **JWT Signing**: HS256 symmetric HMAC using `JWT_SECRET`
- **Access Token TTL**: 15 minutes (`900000` ms)
- **Refresh Token TTL**: 7 days (`604800000` ms)
- **Security Standard**: Hashed token storage (SHA-256) — plaintext refresh tokens are never persisted in the database.

---

## 2. Database Schema (4-Table RBAC)

Schema migrations are managed by Flyway (`src/main/resources/db/migration/`):

1. **`V1__create_users_table.sql`**: Identity storage (`id UUID PK`, `username UNIQUE`, `email UNIQUE`, `password_hash`, `enabled`, timestamps).
2. **`V2__create_roles_table.sql`**: Role definitions (`id UUID PK`, `name UNIQUE`, `description`). Pre-seeds `ROLE_USER` and `ROLE_ADMIN`.
3. **`V3__create_user_roles_table.sql`**: Composite join table (`user_id`, `role_id`).
4. **`V4__create_refresh_tokens_table.sql`**: Session management (`id UUID PK`, `user_id FK`, `token_hash UNIQUE`, `revoked`, `expires_at`, timestamps).

---

## 3. Security & Token Lifecycle

### Refresh Token Rotation with Reuse Detection
1. When `/api/v1/auth/login` succeeds, a raw UUID refresh token is returned to the client, while its SHA-256 hash is saved to the database.
2. When `/api/v1/auth/refresh` is called:
   - The token hash is looked up in `refresh_tokens`.
   - If the token is expired or revoked, an exception is raised.
   - **Reuse Detection**: If a revoked token is re-submitted, all active refresh tokens for that user are immediately revoked to prevent session hijacking.
   - If valid, the current token is revoked and an entirely new access token + refresh token pair is issued.

### Background Token Cleanup
`TokenCleanupScheduler` runs periodically (default: daily at 3:00 AM via cron) to purge expired and revoked refresh tokens from the database.

---

## 4. Default Seeded Accounts

On startup, `DataSeeder` automatically provisions two accounts if they do not exist:

| Username | Password | Assigned Roles |
|---|---|---|
| `admin` | `Admin@123456` | `ROLE_ADMIN`, `ROLE_USER` |
| `user` | `User@123456` | `ROLE_USER` |

---

## 5. Configuration & Environment Variables

| Variable | Property Path | Default Value | Description |
|---|---|---|---|
| `SERVER_PORT` | `server.port` | `8081` | HTTP port |
| `DB_HOST` | `spring.datasource.url` | `localhost` | PostgreSQL host |
| `DB_PORT` | `spring.datasource.url` | `5432` | PostgreSQL port |
| `DB_NAME` | `spring.datasource.url` | `sentinelpay_auth` | Database name |
| `DB_USERNAME` | `spring.datasource.username` | `sentinelpay` | Database user |
| `DB_PASSWORD` | `spring.datasource.password` | `sentinelpay` | Database password |
| `JWT_SECRET` | `jwt.secret` | *(development fallback string)* | HS256 HMAC secret key (minimum 256 bits) |
| `JWT_ACCESS_EXPIRATION` | `jwt.access-token-expiration-ms` | `900000` (15 mins) | Access token validity in ms |
| `JWT_REFRESH_EXPIRATION` | `jwt.refresh-token-expiration-ms` | `604800000` (7 days) | Refresh token validity in ms |
| `AUTH_SEED_ENABLED` | `auth.seed.enabled` | `true` | Enable/disable auto-seeding of test accounts |
| `AUTH_TOKEN_CLEANUP_CRON` | `auth.token-cleanup.cron` | `0 0 3 * * ?` | Cron schedule for purging dead tokens |

---

## 6. API Reference

### 6.1 User Registration
- **`POST /api/v1/auth/register`**
- **Request Body**:
  ```json
  {
    "username": "alice",
    "email": "alice@example.com",
    "password": "Password@123"
  }
  ```
- **Response `201 Created`**:
  ```json
  {
    "id": "76e33db0-6ebc-4734-9214-e0b0e51381aa",
    "username": "alice",
    "email": "alice@example.com",
    "roles": ["ROLE_USER"]
  }
  ```

### 6.2 User Login
- **`POST /api/v1/auth/login`**
- **Request Body**:
  ```json
  {
    "username": "user",
    "password": "User@123456"
  }
  ```
- **Response `200 OK`**:
  ```json
  {
    "accessToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
    "refreshToken": "7c13a07b-8356-4277-bf30-4e4b52c0199e",
    "tokenType": "Bearer",
    "expiresIn": 900
  }
  ```

### 6.3 Refresh Token Rotation
- **`POST /api/v1/auth/refresh`**
- **Request Body**:
  ```json
  {
    "refreshToken": "7c13a07b-8356-4277-bf30-4e4b52c0199e"
  }
  ```
- **Response `200 OK`**:
  ```json
  {
    "accessToken": "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9...",
    "refreshToken": "0258163f-652a-4a25-961f-d748f22fa2ff",
    "tokenType": "Bearer",
    "expiresIn": 900
  }
  ```

### 6.4 Health Endpoint
- **`GET /actuator/health`**
- **Response `200 OK`**: `{"status": "UP"}`

---

## 7. How to Run Locally

### With PostgreSQL running via Docker:
```bash
# 1. Start postgres in docker
docker-compose up -d postgres

# 2. Run auth-service
./mvnw -pl auth-service spring-boot:run
# On Windows:
.\mvnw.cmd -pl auth-service spring-boot:run
```
