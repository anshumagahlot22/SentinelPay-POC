package com.sentinelpay.gateway;

import com.sun.net.httpserver.HttpServer;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Flux;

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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The real gateway (routing, security, Redis rate limiter) in front of a tiny stub HTTP server
 * that plays every downstream service and records what reached it. Redis runs in Testcontainers.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "jwt.secret=" + GatewayIntegrationTest.SECRET)
class GatewayIntegrationTest {

    static final String SECRET = "gateway-integration-test-secret-key-256-bits";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));

    @Container
    @ServiceConnection(name = "redis")
    static GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    /** Last request each path received, and how many requests got through. */
    static final Map<String, Map<String, List<String>>> seenHeaders = new ConcurrentHashMap<>();
    static final AtomicInteger downstreamHits = new AtomicInteger();
    static final HttpServer stub = startStub();

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            server.setExecutor(Executors.newFixedThreadPool(16));
            server.createContext("/", exchange -> {
                downstreamHits.incrementAndGet();
                seenHeaders.put(exchange.getRequestURI().getPath(), Map.copyOf(exchange.getRequestHeaders()));
                byte[] body = ("{\"stub\":true,\"path\":\"" + exchange.getRequestURI().getPath() + "\"}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                } catch (IOException ignored) {
                    // client went away
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void routes(DynamicPropertyRegistry registry) {
        String stubUrl = "http://localhost:" + stub.getAddress().getPort();
        registry.add("AUTH_SERVICE_URL", () -> stubUrl);
        registry.add("PAYMENT_SERVICE_URL", () -> stubUrl);
        // Port 1 has nothing listening: stands in for a ledger-service that is down.
        registry.add("LEDGER_SERVICE_URL", () -> "http://localhost:1");
    }

    @AfterAll
    static void stopStub() {
        stub.stop(0);
    }

    @Autowired
    private WebTestClient client;

    @LocalServerPort
    private int port;

    @BeforeEach
    void setUp() {
        client = client.mutate().responseTimeout(Duration.ofSeconds(20)).build();
        seenHeaders.clear();
        downstreamHits.set(0);
    }

    private static String token(String role, SecretKey key, Instant expiresAt) {
        return Jwts.builder()
                .subject(role.toLowerCase())
                .claim("userId", UUID.randomUUID().toString())
                .claim("roles", List.of("ROLE_" + role))
                .issuedAt(Date.from(expiresAt.minusSeconds(900)))
                .expiration(Date.from(expiresAt))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    private static String token(String role) {
        return token(role, KEY, Instant.now().plusSeconds(900));
    }

    // ---- Authentication --------------------------------------------------------------------------

    @Test
    void requestWithoutTokenIsStoppedAtTheGateway() {
        client.get().uri("/api/v1/payments/" + UUID.randomUUID())
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().exists("X-Correlation-Id")
                .expectBody()
                .jsonPath("$.errorCode").isEqualTo("AUTHENTICATION_REQUIRED")
                .jsonPath("$.correlationId").isNotEmpty();

        assertThat(downstreamHits.get()).isZero();
    }

    @Test
    void tamperedTokenIsRejected() {
        SecretKey otherKey = Keys.hmacShaKeyFor("someone-elses-secret-key-that-is-256-bits!".getBytes(StandardCharsets.UTF_8));

        client.get().uri("/api/v1/payments")
                .headers(h -> h.setBearerAuth(token("USER", otherKey, Instant.now().plusSeconds(900))))
                .exchange()
                .expectStatus().isUnauthorized();

        assertThat(downstreamHits.get()).isZero();
    }

    @Test
    void expiredTokenIsRejected() {
        // Two minutes past expiry: beyond the decoder's 60-second clock-skew allowance.
        client.get().uri("/api/v1/payments")
                .headers(h -> h.setBearerAuth(token("USER", KEY, Instant.now().minusSeconds(120))))
                .exchange()
                .expectStatus().isUnauthorized();
    }

    @Test
    void loginIsPublicAndRoutedToAuthService() {
        client.post().uri("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"username\":\"user\",\"password\":\"x\"}")
                .exchange()
                .expectStatus().isOk()
                .expectBody().jsonPath("$.path").isEqualTo("/api/v1/auth/login");
    }

    @Test
    void healthIsPublic() {
        client.get().uri("/actuator/health").exchange().expectStatus().isOk();
    }

    // ---- Authorization ---------------------------------------------------------------------------

    @Test
    void userCannotReachTheLedger() {
        client.get().uri("/api/v1/ledger/entries")
                .headers(h -> h.setBearerAuth(token("USER")))
                .exchange()
                .expectStatus().isForbidden()
                .expectBody().jsonPath("$.errorCode").isEqualTo("ACCESS_DENIED");
    }

    @Test
    void userCannotRefund() {
        client.post().uri("/api/v1/payments/" + UUID.randomUUID() + "/refunds")
                .headers(h -> h.setBearerAuth(token("USER")))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"amount\":10,\"reason\":\"x\"}")
                .exchange()
                .expectStatus().isForbidden();

        assertThat(downstreamHits.get()).isZero();
    }

    @Test
    void adminCanRefundThroughTheGateway() {
        String path = "/api/v1/payments/" + UUID.randomUUID() + "/refunds";
        client.post().uri(path)
                .headers(h -> h.setBearerAuth(token("ADMIN")))
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"amount\":10,\"reason\":\"x\"}")
                .exchange()
                .expectStatus().isOk();

        assertThat(seenHeaders).containsKey(path);
    }

    @Test
    void adminCircuitBreakerRoute_isRewrittenToPaymentActuator_andAdminOnly() {
        client.get().uri("/api/v1/admin/payment/circuitbreakers")
                .headers(h -> h.setBearerAuth(token("USER")))
                .exchange()
                .expectStatus().isForbidden();

        client.get().uri("/api/v1/admin/payment/circuitbreakers")
                .headers(h -> h.setBearerAuth(token("ADMIN")))
                .exchange()
                .expectStatus().isOk();

        assertThat(seenHeaders).containsKey("/actuator/circuitbreakers");
    }

    // ---- Routing and headers ---------------------------------------------------------------------

    @Test
    void userPaymentRequestReachesPaymentServiceWithTokenAndCorrelationId() {
        String bearer = token("USER");
        EntityExchangeResult<byte[]> result = client.post().uri("/api/v1/payments")
                .headers(h -> {
                    h.setBearerAuth(bearer);
                    h.add("Idempotency-Key", UUID.randomUUID().toString());
                })
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{}")
                .exchange()
                .expectStatus().isOk()
                .expectBody().returnResult();

        String correlationId = result.getResponseHeaders().getFirst("X-Correlation-Id");
        Map<String, List<String>> downstream = seenHeaders.get("/api/v1/payments");
        assertThat(correlationId).isNotBlank();
        // The JDK stub normalises header names to "X-correlation-id" style, so look them up case-insensitively.
        assertThat(header(downstream, "X-Correlation-Id")).isEqualTo(correlationId);
        assertThat(header(downstream, "Authorization")).isEqualTo("Bearer " + bearer);
        assertThat(header(downstream, "Idempotency-Key")).isNotBlank();
    }

    @Test
    void sensibleClientCorrelationIdIsKept() {
        client.get().uri("/api/v1/payments")
                .headers(h -> {
                    h.setBearerAuth(token("USER"));
                    h.add("X-Correlation-Id", "demo-run-42");
                })
                .exchange()
                .expectStatus().isOk()
                .expectHeader().valueEquals("X-Correlation-Id", "demo-run-42");

        assertThat(header(seenHeaders.get("/api/v1/payments"), "X-Correlation-Id")).isEqualTo("demo-run-42");
    }

    @Test
    void unsafeClientCorrelationIdIsReplaced() {
        client.get().uri("/api/v1/payments")
                .headers(h -> {
                    h.setBearerAuth(token("USER"));
                    h.add("X-Correlation-Id", "fake\" level=ERROR msg=\"forged");
                })
                .exchange()
                .expectStatus().isOk()
                .expectHeader().value("X-Correlation-Id", id -> assertThat(UUID.fromString(id)).isNotNull());
    }

    @Test
    void downServiceGivesA503WithTheStandardBody() {
        client.get().uri("/api/v1/ledger/entries")
                .headers(h -> h.setBearerAuth(token("ADMIN")))
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectBody()
                .jsonPath("$.errorCode").isEqualTo("SERVICE_UNAVAILABLE")
                .jsonPath("$.path").isEqualTo("/api/v1/ledger/entries");
    }

    @Test
    void unknownPathIs404ForASignedInUser() {
        client.get().uri("/api/v1/nothing-here")
                .headers(h -> h.setBearerAuth(token("USER")))
                .exchange()
                .expectStatus().isNotFound()
                .expectBody().jsonPath("$.errorCode").isEqualTo("NOT_FOUND");
    }

    // ---- Rate limiting ---------------------------------------------------------------------------

    @Test
    void burstOf50FromOneUserIsCutWith429WhileAnotherUserIsUnaffected() {
        // Same shape as demo 11: 50 requests at once from one user. The payment route allows a
        // burst of 20 and refills 10 per second, so most of the 50 must be refused.
        String noisyUser = token("USER");
        WebClient webClient = WebClient.create("http://localhost:" + port);
        List<ResponseEntity<String>> responses = Flux.range(0, 50)
                .flatMap(i -> webClient.get().uri("/api/v1/payments")
                        .headers(h -> h.setBearerAuth(noisyUser))
                        .exchangeToMono(r -> r.toEntity(String.class)), 50)
                .collectList()
                .block(Duration.ofSeconds(30));

        assertThat(responses).hasSize(50);
        List<ResponseEntity<String>> limited = responses.stream()
                .filter(r -> r.getStatusCode().value() == 429)
                .toList();
        long ok = responses.stream().filter(r -> r.getStatusCode().is2xxSuccessful()).count();
        assertThat(limited).as("requests refused with 429").hasSizeGreaterThanOrEqualTo(20);
        assertThat(ok).as("requests let through").isBetween(1L, 30L);
        assertThat(limited.get(0).getBody()).contains("RATE_LIMIT_EXCEEDED");
        assertThat(limited.get(0).getHeaders().getFirst("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(limited.get(0).getHeaders().getFirst("X-Correlation-Id")).isNotBlank();

        // A different user has a separate bucket.
        client.get().uri("/api/v1/payments")
                .headers(h -> h.setBearerAuth(token("USER")))
                .exchange()
                .expectStatus().isOk();
    }

    private static String header(Map<String, List<String>> headers, String name) {
        if (headers == null) {
            return null;
        }
        return headers.entrySet().stream()
                .filter(e -> e.getKey().equalsIgnoreCase(name))
                .map(e -> e.getValue().get(0))
                .findFirst()
                .orElse(null);
    }
}
