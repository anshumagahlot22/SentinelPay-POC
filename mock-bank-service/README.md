# mock-bank-service

A stand-in for the card bank that `payment-service` charges. Port **8085**. No database: decisions live in memory.

## Contract

`POST /api/v1/bank/charges`

```json
{ "paymentId": "uuid", "merchantOrderId": "order-42", "amount": 120.50, "currency": "USD", "cardToken": "tok_visa_4242" }
```

Answer (always HTTP 200 when the bank is up, decline included):

```json
{ "paymentId": "uuid", "approved": true, "authorizationCode": "AUTH-1A2B3C4D", "declineReason": null }
```

- **Idempotent by `paymentId`.** The first answer for a paymentId is stored; a repeat call gets the same answer and is not charged again. This is what makes a retried bank call safe.
- Card tokens starting with `tok_decline` are always declined ("Card declined").
- Invalid body → 400 `INVALID_CHARGE_REQUEST`. DOWN mode → 503 `BANK_UNAVAILABLE`.

## Modes

| Mode | Behaviour | Used for |
|------|-----------|----------|
| `SUCCESS` | Approve (unless the token asks for a decline) | Happy path |
| `DECLINE` | Decline every new charge | Decline handling, "never retry a decline" |
| `SLOW` | Wait `delay` (default 10s), then approve | Time limiter (3s) and bulkhead demos |
| `DOWN` | HTTP 503 on every call, replays included | Circuit breaker CLOSED → OPEN → HALF_OPEN → CLOSED |

Set at startup with `MOCK_BANK_MODE` / `MOCK_BANK_DELAY`, or at runtime:

```bash
curl -X PUT localhost:8085/api/v1/bank/admin/behavior -H 'Content-Type: application/json' -d '{"mode":"SLOW","delayMs":10000}'
curl localhost:8085/api/v1/bank/admin/behavior      # mode + counters (chargesApproved = real charges)
curl -X POST localhost:8085/api/v1/bank/admin/reset # forget decisions and counters
```

The admin endpoints have no auth on purpose: the service is never routed through the API gateway and is meant to be reachable only inside the Docker network (and from the host during a demo).

## Tests

- `BankSimulatorTest`: each mode, decline token, replay returns the same answer, 20 concurrent calls for one paymentId charge once, reset.
- `MockBankApiTest`: the HTTP contract, 400/503 bodies, admin endpoints.
