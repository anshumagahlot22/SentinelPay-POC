# api-gateway

The single entry point to SentinelPay. Port **8080**. Built on Spring Cloud Gateway (reactive, Netty). No database; Redis holds the rate-limit counters.

## Routes

| Path | Goes to | Rate limit (per key) |
|------|---------|----------------------|
| `/api/v1/auth/**` | auth-service `${AUTH_SERVICE_URL}` (default `http://localhost:8081`) | 5 req/s, burst 10 |
| `/api/v1/payments`, `/api/v1/payments/**` | payment-service `${PAYMENT_SERVICE_URL}` (default `:8082`) | 10 req/s, burst 20 |
| `/api/v1/ledger/**` | ledger-service `${LEDGER_SERVICE_URL}` (default `:8083`) | 10 req/s, burst 20 |
| `/api/v1/admin/payment/circuitbreakers[/**]`, `.../circuitbreakerevents[/**]` | payment-service `/actuator/circuitbreakers…` (path rewritten), ADMIN only | none |

## Request pipeline

1. **`CorrelationIdWebFilter`** (WebFilter, highest precedence). Keeps a client `X-Correlation-Id` if it matches `^[A-Za-z0-9-]{1,64}$`, otherwise generates a UUID (this blocks log injection). Sets it on the forwarded request and the response. Also strips the client's `Cookie` and `X-Forwarded-For`. It is a WebFilter, not a gateway GlobalFilter, so that the 401/403 responses Spring Security writes also carry the ID.
2. **`RateLimitResponseWebFilter`**. Wraps the response so that when the rate limiter rejects a request, the body is the standard `ApiError` (`429 RATE_LIMIT_EXCEEDED`) with `Retry-After: 1`, instead of an empty 429.
3. **Spring Security** (`SecurityConfig`): OAuth2 resource server that validates the HS256 JWT issued by auth-service (`JWT_SECRET`, same as the other services). The token must carry a `userId` claim; roles come from the `roles` claim (`ROLE_USER`, `ROLE_ADMIN`).
4. **Routing** with the `RequestRateLimiter` filter (`RedisRateLimiter`, token bucket). The key is `user:<userId>` for a signed-in caller and `ip:<socket address>` otherwise. `X-Forwarded-For` is never trusted for the key.

## Access matrix (checked here, and again in each service)

| Path | Anonymous | ROLE_USER | ROLE_ADMIN |
|------|-----------|-----------|------------|
| `POST /api/v1/auth/{register,login,refresh}` | yes | yes | yes |
| `GET /actuator/health`, `/actuator/info` | yes | yes | yes |
| `POST /api/v1/payments/{id}/refunds` | 401 | 403 | yes |
| `/api/v1/payments/**` (other) | 401 | yes | yes |
| `/api/v1/ledger/**` | 401 | 403 | yes |
| `/api/v1/admin/**` | 401 | 403 | yes |
| anything else | 401 | routed or 404 | routed or 404 |

## Errors

All gateway-made errors use the standard `ApiError` body with the correlation ID:

| Situation | Status | errorCode |
|-----------|--------|-----------|
| No, expired, tampered token | 401 | `AUTHENTICATION_REQUIRED` |
| Wrong role | 403 | `ACCESS_DENIED` |
| Rate limit hit | 429 | `RATE_LIMIT_EXCEEDED` |
| Downstream refuses the connection or its host does not resolve | 503 | `SERVICE_UNAVAILABLE` |
| Downstream too slow (response timeout 15s) | 504 | `GATEWAY_TIMEOUT` |
| No route | 404 | `NOT_FOUND` |

## Environment

`JWT_SECRET` (required, no default), `REDIS_HOST` / `REDIS_PORT`, `AUTH_SERVICE_URL`, `PAYMENT_SERVICE_URL`, `LEDGER_SERVICE_URL`.

## Tests

`GatewayIntegrationTest` (15 tests) starts Redis in Testcontainers and a small in-process HTTP stub for the downstream services. It covers the 401 cases (missing, tampered, expired token), the 403 cases, public login and health, header propagation, correlation ID keep/replace, a down service (503), an unknown path (404), the admin circuit-breaker route and a burst of 50 concurrent requests from one user (429s with the standard body, while another user is still served).

```bash
mvn -pl api-gateway -am test
```
