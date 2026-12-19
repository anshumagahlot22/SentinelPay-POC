package com.sentinelpay.payment.integration;

import com.sentinelpay.payment.bank.ResilientBankClient;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The real Resilience4j wiring from application.yml (only the open-state wait is shortened)
 * against a stub bank over HTTP: circuit transitions, fast 503s while open, the 3s time limit,
 * and no retry on a decline.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "jwt.secret=" + BankResilienceIntegrationTest.SECRET,
        "payment.idempotency.cleanup-enabled=false",
        "payment.outbox.publisher.enabled=false",
        "spring.kafka.admin.auto-create=false",
        "resilience4j.circuitbreaker.instances.bank.wait-duration-in-open-state=2s"
})
class BankResilienceIntegrationTest {

    static final String SECRET = "integration-test-secret-key-that-is-at-least-256-bits";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    /** Stub bank: "ok", "decline", "fail" (503) or "slow" (5s). */
    static volatile String mode = "ok";
    static final AtomicInteger bankHits = new AtomicInteger();
    static final HttpServer bankStub = startBank();

    @DynamicPropertySource
    static void bankUrl(DynamicPropertyRegistry registry) {
        registry.add("bank.base-url", () -> "http://localhost:" + bankStub.getAddress().getPort());
    }

    @AfterAll
    static void stopBank() {
        bankStub.stop(0);
    }

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired CircuitBreakerRegistry circuitBreakers;

    private CircuitBreaker breaker() {
        return circuitBreakers.circuitBreaker(ResilientBankClient.NAME);
    }

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE refunds, idempotency_keys, outbox, payments");
        mode = "ok";
        bankHits.set(0);
        breaker().reset();
    }

    private static HttpServer startBank() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool());
            server.createContext("/api/v1/bank/charges", exchange -> {
                bankHits.incrementAndGet();
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String paymentId = body.replaceAll(".*\"paymentId\"\\s*:\\s*\"([^\"]+)\".*", "$1");
                switch (mode) {
                    case "fail" -> respond(exchange, 503, "{\"errorCode\":\"BANK_UNAVAILABLE\"}");
                    case "slow" -> {
                        sleep(5_000);
                        respond(exchange, 200, approved(paymentId));
                    }
                    case "decline" -> respond(exchange, 200, """
                            {"paymentId":"%s","approved":false,"authorizationCode":null,"declineReason":"Card declined"}
                            """.formatted(paymentId));
                    default -> respond(exchange, 200, approved(paymentId));
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String approved(String paymentId) {
        return """
                {"paymentId":"%s","approved":true,"authorizationCode":"AUTH-STUB","declineReason":null}
                """.formatted(paymentId);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        try {
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        } catch (IOException ignored) {
            // the client already gave up (time limiter); nothing to do
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private String token(String role) {
        return Jwts.builder().subject("u").claim("userId", UUID.randomUUID().toString()).claim("roles", List.of(role))
                .issuedAt(new Date()).expiration(Date.from(Instant.now().plusSeconds(600))).signWith(KEY).compact();
    }

    private ResponseEntity<Map> pay() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token("ROLE_USER"));
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        String body = """
                {"merchantOrderId":"ORD-R-1","amount":20.00,"currency":"USD",
                 "paymentMethod":{"type":"CARD","cardToken":"tok_r_1","last4":"4242","brand":"VISA"}}
                """;
        return http.exchange("/api/v1/payments", HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
    }

    @Test
    void decline_isCalledOnce_andReturnedAsDeclined() {
        mode = "decline";

        ResponseEntity<Map> response = pay();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(response.getBody()).containsEntry("status", "DECLINED");
        assertThat(bankHits.get()).isEqualTo(1);
    }

    @Test
    void failingBank_opensTheCircuit_thenFailsFast_thenRecovers() {
        mode = "fail";

        // Each payment makes 3 attempts (1 + 2 retries); 2 payments exceed the 5-call minimum.
        for (int i = 0; i < 2; i++) {
            ResponseEntity<Map> r = pay();
            assertThat(r.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(r.getBody()).containsEntry("errorCode", "PAYMENT_GATEWAY_UNAVAILABLE");
        }
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // Actuator shows the state to an admin.
        HttpHeaders admin = new HttpHeaders();
        admin.setBearerAuth(token("ROLE_ADMIN"));
        ResponseEntity<String> actuator = http.exchange("/actuator/circuitbreakers", HttpMethod.GET,
                new HttpEntity<>(admin), String.class);
        assertThat(actuator.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(actuator.getBody()).contains("\"bank\"").contains("OPEN");

        // The bank being down must not make payment-service itself report DOWN.
        ResponseEntity<String> health = http.getForEntity("/actuator/health", String.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(health.getBody()).contains("CIRCUIT_OPEN");

        // While open: fast 503, the bank is not called, the payment is recorded as FAILED.
        int hits = bankHits.get();
        long start = System.nanoTime();
        ResponseEntity<Map> fast = pay();
        long ms = Duration.ofNanos(System.nanoTime() - start).toMillis();
        assertThat(fast.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ms).isLessThan(1_000);
        assertThat(bankHits.get()).isEqualTo(hits);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments WHERE status = 'FAILED'", Integer.class))
                .isEqualTo(3);

        // The bank recovers: after the open wait the breaker half-opens and trial calls close it.
        mode = "ok";
        await().atMost(Duration.ofSeconds(10)).until(() -> breaker().getState() == CircuitBreaker.State.HALF_OPEN);
        for (int i = 0; i < 3; i++) {
            assertThat(pay().getBody()).containsEntry("status", "CAPTURED");
        }
        assertThat(breaker().getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void slowBank_isCutOffAtThreeSeconds_withoutRetry() {
        mode = "slow";

        long start = System.nanoTime();
        ResponseEntity<Map> response = pay();
        long ms = Duration.ofNanos(System.nanoTime() - start).toMillis();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(ms).isBetween(2_900L, 4_500L);   // the 3s time limit, not the bank's 5s
        assertThat(bankHits.get()).isEqualTo(1);     // a timeout is not retried
    }

    @Test
    void unauthenticatedOrUserCannotReadCircuitBreakers() {
        assertThat(http.getForEntity("/actuator/circuitbreakers", String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        HttpHeaders user = new HttpHeaders();
        user.setBearerAuth(token("ROLE_USER"));
        assertThat(http.exchange("/actuator/circuitbreakers", HttpMethod.GET, new HttpEntity<>(user), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
}
