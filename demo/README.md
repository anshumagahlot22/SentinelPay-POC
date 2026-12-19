# Demo scripts

One script per scenario in section 4 of the specification. Each prints PASS or FAIL per check.

```bash
cp .env.example .env            # set JWT_SECRET (32+ bytes) and DB_PASSWORD
docker compose up --build -d    # wait until sentinelpay-gateway is healthy
./demo/run-all.sh               # or run one: ./demo/05-concurrent-same-key.sh
```

Needs `curl`, `jq`, `openssl` and `docker` on the host. Users: `user` / `User@123456` and `admin` / `Admin@123456` (seeded by auth-service).

| # | Script | Shows |
|---|--------|-------|
| 1 | `01-happy-path.sh` | 201 CAPTURED, masked card, one ledger entry |
| 2 | `02-jwt-rejected.sh` | 401 for no token, an expired (correctly signed) token and a tampered token |
| 3 | `03-role-matrix.sh` | 403 when a USER reads someone else's payment, refunds or reads the ledger |
| 4 | `04-idempotent-retry.sh` | same key three times: one payment ID, one bank charge, one ledger entry |
| 5 | `05-concurrent-same-key.sh` | 20 parallel requests with one key: one payment, one charge, one ledger entry |
| 6 | `06-key-conflict.sh` | same key, different amount: 409 `IDEMPOTENCY_KEY_CONFLICT` |
| 7 | `07-circuit-breaker.sh` | bank DOWN: CLOSED → OPEN, fast 503s with no bank calls, then HALF_OPEN → CLOSED |
| 8 | `08-time-limiter-bulkhead.sh` | bank 10s slow: cut at 3s; of 15 parallel requests at most 10 wait on the bank |
| 9 | `09-duplicate-kafka-event.sh` | the same event re-published twice: still one ledger entry |
| 10 | `10-outbox-crash-recovery.sh` | payment committed with Kafka down, service killed, event delivered after restart |
| 11 | `11-rate-limit.sh` | 50 parallel requests from one user: 429 `RATE_LIMIT_EXCEEDED` |

The mock bank's control port is bound to `127.0.0.1:8085` so scripts 7 and 8 can switch its mode. The circuit breaker state is read through the gateway's admin-only route `/api/v1/admin/payment/circuitbreakers`.

`requests.http` has every endpoint for the IntelliJ or VS Code REST client.
