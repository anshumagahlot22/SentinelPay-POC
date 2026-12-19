# SentinelPay — Common Library (`common-lib`)

`common-lib` is an internal shared Maven library packaged with zero web server dependencies. It provides core domain models, enums, exception contracts, security hashing utilities, and cross-cutting DTOs shared across all microservices in the SentinelPay platform.

---

## 1. Exported Packages & Classes

### `com.sentinelpay.common.dto`
- **`ApiError`**: Standardized immutable RFC 7807-inspired JSON response record returned for all non-2xx API errors:
  - `timestamp` (`Instant`)
  - `status` (`int`)
  - `errorCode` (`String`)
  - `message` (`String`)
  - `correlationId` (`String`)
  - `path` (`String`)

### `com.sentinelpay.common.event`
- **`PaymentEvent`**: the Kafka event contract for the `payment-events` topic, shared by `payment-service` (producer, via its outbox) and `ledger-service` (consumer). Fields: `eventId` (UUID, the consumer's dedupe key), `eventType` (`PAYMENT_CAPTURED | PAYMENT_DECLINED | PAYMENT_FAILED | PAYMENT_REFUNDED`), `paymentId` (the partition key), `merchantOrderId`, `userId`, `amount` (`BigDecimal`), `currency`, `status`, `correlationId`, `occurredAt` (ISO-8601 UTC). For `PAYMENT_REFUNDED`, `amount` is the refunded amount. No card data, not even masked.

### `com.sentinelpay.common.enums`
- **`Role`**: Strongly-typed platform security roles (`ROLE_USER`, `ROLE_ADMIN`).

### `com.sentinelpay.common.util`
- **`TokenHashUtil`**: Cryptographic utility providing SHA-256 hashing for tokens and constant-time string comparison (`MessageDigest.isEqual`) to defend against timing attacks.
- **`CardMaskingUtil`**: Card masking so a raw PAN is never stored, logged or returned:
  - `maskFromLast4("4242")` → `**** **** **** 4242` (throws `IllegalArgumentException` unless exactly 4 digits)
  - `maskPan("4111-1111-1111-1111")` → `**** **** **** 1111` (strips non-digits; returns `**** **** **** ****` for null or fewer than 4 digits)

### Tests
`ApiErrorTest`, `RoleTest`, `CardMaskingUtilTest`, `PaymentEventTest`. Run with `./mvnw test -pl common-lib`.

---

## 2. Planned Additions (Future Phases)

- **`PaymentStatus`**: Lives in `payment-service`. `PaymentEvent.status` is a plain string so `ledger-service` doesn't depend on the payment state machine; move the enum here only if a second service needs its rules.
- **Shared exceptions**: Domain exceptions (`IdempotencyConflictException`, `PaymentNotFoundException`, ...) currently live in `payment-service`. Promote only the ones a second service needs.

---

## 3. Maven Usage

Any SentinelPay service imports `common-lib` through dependency management defined in the root parent POM:

```xml
<dependency>
    <groupId>com.sentinelpay</groupId>
    <artifactId>common-lib</artifactId>
</dependency>
```
