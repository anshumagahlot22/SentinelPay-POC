package com.sentinelpay.payment.integration;

import com.sentinelpay.payment.bank.BankChargeResult;
import com.sentinelpay.payment.bank.BankClient;
import com.sentinelpay.payment.dto.PaymentResponse;
import com.sentinelpay.payment.enums.PaymentStatus;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Idempotency against a real PostgreSQL (Testcontainers), through the real HTTP stack and
 * security chain. Only the bank is mocked, and it counts how many times it is charged.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "jwt.secret=" + PaymentIdempotencyIntegrationTest.SECRET,
        "payment.idempotency.cleanup-enabled=false",
        // Kafka is not part of this test: the outbox rows are asserted in the database.
        "payment.outbox.publisher.enabled=false",
        "spring.kafka.admin.auto-create=false"
})
class PaymentIdempotencyIntegrationTest {

    static final String SECRET = "integration-test-secret-key-that-is-at-least-256-bits";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @MockBean BankClient bank;

    private final AtomicInteger bankCharges = new AtomicInteger();
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE refunds, idempotency_keys, outbox, payments");
        bankCharges.set(0);
        when(bank.charge(any())).thenAnswer(inv -> {
            bankCharges.incrementAndGet();
            Thread.sleep(300);           // a realistic bank round trip widens the race window
            return BankChargeResult.approved("AUTH-" + UUID.randomUUID());
        });
    }

    private String token(UUID user) {
        return Jwts.builder().subject("user").claim("userId", user.toString()).claim("roles", List.of("ROLE_USER"))
                .issuedAt(new Date()).expiration(Date.from(Instant.now().plusSeconds(600))).signWith(KEY).compact();
    }

    private ResponseEntity<Map> post(UUID idempotencyKey, String amount) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token(userId));
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", idempotencyKey.toString());
        String body = """
                {"merchantOrderId":"ORD-IT-1","amount":%s,"currency":"USD",
                 "paymentMethod":{"type":"CARD","cardToken":"tok_it_123","last4":"4242","brand":"VISA"}}
                """.formatted(amount);
        return http.exchange("/api/v1/payments", HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
    }

    private int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    @Test
    void happyPath_persistsCapturedPaymentAndOneOutboxEvent() {
        ResponseEntity<Map> response = post(UUID.randomUUID(), "249.99");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).containsEntry("status", "CAPTURED")
                .containsEntry("maskedCard", "**** **** **** 4242")
                .doesNotContainKey("cardToken");
        assertThat(count("SELECT count(*) FROM payments WHERE status = 'CAPTURED'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox WHERE event_type = 'PAYMENT_CAPTURED' AND NOT processed")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM idempotency_keys WHERE status = 'COMPLETED'")).isEqualTo(1);
        // The amount is stored as NUMERIC(19,4), so compare by value, never by string or equals().
        assertThat(new java.math.BigDecimal(jdbc.queryForObject("SELECT payload->>'amount' FROM outbox", String.class)))
                .isEqualByComparingTo("249.99");
    }

    @Test
    void sequentialRetry_sameKey_returnsSamePaymentAndChargesOnce() {
        UUID key = UUID.randomUUID();

        ResponseEntity<Map> first = post(key, "50.00");
        ResponseEntity<Map> second = post(key, "50.00");
        ResponseEntity<Map> third = post(key, "50.0");   // same amount, different formatting

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(third.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getBody().get("paymentId")).isEqualTo(first.getBody().get("paymentId"));
        assertThat(third.getBody().get("paymentId")).isEqualTo(first.getBody().get("paymentId"));
        assertThat(bankCharges.get()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM payments")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox")).isEqualTo(1);
    }

    @Test
    void sameKey_differentPayload_is409AndDoesNotCharge() {
        UUID key = UUID.randomUUID();
        post(key, "50.00");

        ResponseEntity<Map> conflict = post(key, "75.00");

        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody()).containsEntry("errorCode", "IDEMPOTENCY_KEY_CONFLICT");
        assertThat(bankCharges.get()).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM payments")).isEqualTo(1);
    }

    /**
     * The race the spec cares about: N parallel requests with one Idempotency-Key. Every thread
     * waits on a latch and fires at the same moment; afterwards exactly one bank charge, one
     * payment row and one outbox event may exist.
     */
    @Test
    void twentyConcurrentRequests_sameKey_exactlyOneCharge() throws Exception {
        int threads = 20;
        UUID key = UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ResponseEntity<Map>>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit((Callable<ResponseEntity<Map>>) () -> {
                start.await();
                return post(key, "99.99");
            }));
        }
        start.countDown();

        List<ResponseEntity<Map>> responses = new ArrayList<>();
        for (Future<ResponseEntity<Map>> f : futures) {
            responses.add(f.get(30, TimeUnit.SECONDS));
        }
        pool.shutdown();

        long created = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.CREATED).count();
        long replayed = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.OK).count();
        long inProgress = responses.stream().filter(r -> r.getStatusCode() == HttpStatus.CONFLICT
                && "IDEMPOTENCY_REQUEST_IN_PROGRESS".equals(r.getBody().get("errorCode"))).count();

        assertThat(created).as("exactly one request creates the payment").isEqualTo(1);
        assertThat(created + replayed + inProgress).as("every other request is a replay or in-progress")
                .isEqualTo(threads);
        assertThat(responses.stream().filter(r -> r.getStatusCode().is2xxSuccessful())
                .map(r -> r.getBody().get("paymentId")).distinct()).hasSize(1);

        assertThat(bankCharges.get()).as("bank charged once").isEqualTo(1);
        assertThat(count("SELECT count(*) FROM payments")).as("one payment row").isEqualTo(1);
        assertThat(count("SELECT count(*) FROM idempotency_keys")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox")).as("one event for the ledger").isEqualTo(1);

        // After the winner finishes, a late retry gets the stored result.
        ResponseEntity<Map> late = post(key, "99.99");
        assertThat(late.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(late.getBody().get("status")).isEqualTo(PaymentStatus.CAPTURED.name());
    }

    @Test
    void refundsCannotExceedTheCapturedAmount() {
        ResponseEntity<Map> created = post(UUID.randomUUID(), "100.00");
        String paymentId = (String) created.getBody().get("paymentId");
        UUID admin = UUID.randomUUID();
        String adminToken = Jwts.builder().subject("admin").claim("userId", admin.toString())
                .claim("roles", List.of("ROLE_ADMIN", "ROLE_USER")).issuedAt(new Date())
                .expiration(Date.from(Instant.now().plusSeconds(600))).signWith(KEY).compact();
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(adminToken);
        headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<Map> partial = http.exchange("/api/v1/payments/" + paymentId + "/refunds", HttpMethod.POST,
                new HttpEntity<>("{\"amount\":60.00,\"reason\":\"damaged\"}", headers), Map.class);
        ResponseEntity<Map> tooMuch = http.exchange("/api/v1/payments/" + paymentId + "/refunds", HttpMethod.POST,
                new HttpEntity<>("{\"amount\":40.01,\"reason\":\"again\"}", headers), Map.class);
        ResponseEntity<Map> rest = http.exchange("/api/v1/payments/" + paymentId + "/refunds", HttpMethod.POST,
                new HttpEntity<>("{\"amount\":40.00,\"reason\":\"rest\"}", headers), Map.class);

        assertThat(partial.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(partial.getBody()).containsEntry("paymentStatus", "PARTIALLY_REFUNDED");
        assertThat(tooMuch.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(rest.getBody()).containsEntry("paymentStatus", "REFUNDED");
        assertThat(count("SELECT count(*) FROM refunds")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM outbox WHERE event_type = 'PAYMENT_REFUNDED'")).isEqualTo(2);
    }
}
