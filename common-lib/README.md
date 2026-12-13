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

### `com.sentinelpay.common.enums`
- **`Role`**: Strongly-typed platform security roles (`ROLE_USER`, `ROLE_ADMIN`).

### `com.sentinelpay.common.util`
- **`TokenHashUtil`**: Cryptographic utility providing SHA-256 hashing for tokens and constant-time string comparison (`MessageDigest.isEqual`) to defend against timing attacks.
- **`CardMaskingUtil`**: Card masking so a raw PAN is never stored, logged or returned:
  - `maskFromLast4("4242")` → `**** **** **** 4242` (throws `IllegalArgumentException` unless exactly 4 digits)
  - `maskPan("4111-1111-1111-1111")` → `**** **** **** 1111` (strips non-digits; returns `**** **** **** ****` for null or fewer than 4 digits)

### Tests
`ApiErrorTest`, `RoleTest`, `CardMaskingUtilTest`. Run with `./mvnw test -pl common-lib`.

---

## 2. Planned Additions (Future Phases)

- **`PaymentEvent`**: Kafka event contract for the `payment-events` topic (`eventId`, `eventType`, `paymentId`, `userId`, `amount`, `currency`, `status`, `correlationId`, `occurredAt`). It belongs here because both `payment-service` (producer) and `ledger-service` (consumer) need it.
- **`PaymentStatus`**: Currently lives in `payment-service` (`com.sentinelpay.payment.enums`). Move it here once `ledger-service` needs it for `PaymentEvent`.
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
