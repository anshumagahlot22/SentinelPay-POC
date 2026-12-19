# ADR 0002: Circuit breaker configuration and behaviour when open

**Status:** Accepted · **Date:** 2026-12-19

## Context

The bank can be slow or down. Without protection every payment request would hold a thread for the full timeout, threads would pile up, and the payment service would fall over with the bank. The spec asks for a circuit breaker, a 3s time limiter, retries on transient errors only (never on a decline), a bulkhead, the circuit state on Actuator, and a documented choice for what happens to a payment while the circuit is open.

## Decision

`ResilientBankClient` wraps the HTTP bank client with Resilience4j, in this order from the outside in:

```
Retry → CircuitBreaker → Bulkhead → TimeLimiter → HTTP call
```

| Pattern | Setting | Why |
|---|---|---|
| Time limiter | 3s per attempt, cancel the running future | the spec's limit; the socket read timeout is 4s as a backstop |
| Bulkhead | 10 concurrent calls, wait at most 100ms | a slow bank can tie up at most 10 threads; the rest get a fast 503 |
| Circuit breaker | count-based window of 10, at least 5 calls, opens at 50% failures, 10s open, 3 trial calls half-open | small enough to react within a few seconds in a demo, large enough that one blip does not open it |
| Retry | 3 attempts, 200ms then 400ms backoff | covers a single dropped connection or 5xx |

What counts as what:

- **Decline:** a normal answer (`approved=false`), not an exception. Never retried, never a circuit failure.
- **5xx / connection refused** (`BankUnavailableException`): retried, recorded as a circuit failure.
- **Timeout** (`BankTimeoutException`): recorded as a circuit failure, **not retried**. A slow bank is the case where retrying hurts most: it multiplies load on the struggling dependency and makes the client wait 9s+ instead of 3s.
- **Our own 4xx** (`IllegalStateException`): neither retried nor counted; it is our bug, not a bank outage.
- **Bulkhead rejection:** not counted by the breaker; the bank never saw the call.

Retry sits outside the breaker so every attempt is counted, and an open circuit (`CallNotPermittedException`) is not retried.

**Behaviour when open: reject.** The payment row is marked **FAILED** with reason "Payment gateway unavailable" and the client gets **503 `PAYMENT_GATEWAY_UNAVAILABLE`** within milliseconds; the bank is not called. We do not queue the payment as PENDING_RETRY.

The state is visible on payment-service's Actuator (`/actuator/circuitbreakers`, `/actuator/circuitbreakerevents`, and in `/actuator/health`), exposed to admins through the gateway at `/api/v1/admin/payment/circuitbreakers`. State transitions are logged at WARN.

## Consequences

- The client always knows the outcome: nothing was charged, try later. No background job may surprise them by charging minutes after they gave up and paid another way.
- Retrying is safe from double charging because the bank is idempotent per paymentId (a retry gets the first decision back), and only the request that won the idempotency claim reaches the bank at all (ADR 0001).
- A replay of the same Idempotency-Key after a FAILED payment returns the same 503; the client uses a new key for a new attempt. That keeps "same key, same answer" strict.
- Proven by `ResilientBankClientTest` (CLOSED → OPEN → HALF_OPEN → CLOSED, no retry on decline or timeout, bulkhead cap), `BankResilienceIntegrationTest` (real wiring over HTTP: fast 503 while open, 3s cut-off, admin-only actuator) and demo scripts 7 and 8.

## Alternatives considered

- **PENDING_RETRY with a background retrier:** better conversion when outages are short, but it needs a retry scheduler, a final-state notification to the client (webhook or polling) and careful handling of a client who retries meanwhile. Too much moving machinery for the POC; noted as a stretch.
- **Time-based sliding window:** fairer under very uneven traffic, but harder to reason about in a demo with a handful of requests.
- **Retrying timeouts:** rejected, see above.
