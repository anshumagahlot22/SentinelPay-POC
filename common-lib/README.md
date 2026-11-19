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

---

## 2. Planned Additions (Future Phases)

- **`CardMaskingUtil`**: PAN sanitization utility (`**** **** **** 1234`) ensuring raw credit card numbers are never stored in databases or logged to MDC.
- **`PaymentStatus`**: State machine enum for payment records (`CREATED`, `AUTHORIZED`, `CAPTURED`, `REFUNDED`, `DECLINED`, `FAILED`).
- **Domain Events**: Base Kafka event contracts (`PaymentEvent`) for event-driven outbox publishing.
- **Domain Exceptions**: Shared base exceptions (`IdempotencyConflictException`, `ResourceNotFoundException`).

---

## 3. Maven Usage

Any SentinelPay service imports `common-lib` through dependency management defined in the root parent POM:

```xml
<dependency>
    <groupId>com.sentinelpay</groupId>
    <artifactId>common-lib</artifactId>
</dependency>
```
