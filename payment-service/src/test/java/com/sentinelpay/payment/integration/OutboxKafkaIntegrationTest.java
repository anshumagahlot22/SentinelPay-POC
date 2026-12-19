package com.sentinelpay.payment.integration;

import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.payment.bank.BankChargeResult;
import com.sentinelpay.payment.bank.BankClient;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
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
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * The outbox relay end to end: a payment made over HTTP ends up on the real Kafka topic,
 * keyed by paymentId, with the correlation ID header, and its outbox row is marked published.
 * Also covers the crash case (scenario 10): a row committed while the publisher was not
 * running is still delivered once it runs.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "jwt.secret=" + OutboxKafkaIntegrationTest.SECRET,
        "payment.outbox.poll-interval-ms=200",
        "payment.outbox.initial-delay-ms=0"
})
class OutboxKafkaIntegrationTest {

    static final String SECRET = "integration-test-secret-key-that-is-at-least-256-bits";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.5.0"));

    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @MockBean BankClient bank;

    @BeforeEach
    void setUp() {
        jdbc.execute("TRUNCATE refunds, idempotency_keys, outbox, payments");
        when(bank.charge(any())).thenReturn(BankChargeResult.approved("AUTH-KAFKA"));
    }

    private ResponseEntity<Map> pay(String correlationId) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(Jwts.builder().subject("user").claim("userId", UUID.randomUUID().toString())
                .claim("roles", List.of("ROLE_USER")).issuedAt(new Date())
                .expiration(Date.from(Instant.now().plusSeconds(600))).signWith(KEY).compact());
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", UUID.randomUUID().toString());
        headers.set("X-Correlation-Id", correlationId);
        String body = """
                {"merchantOrderId":"ORD-K-1","amount":75.50,"currency":"USD",
                 "paymentMethod":{"type":"CARD","cardToken":"tok_k_1","last4":"4242","brand":"VISA"}}
                """;
        return http.exchange("/api/v1/payments", HttpMethod.POST, new HttpEntity<>(body, headers), Map.class);
    }

    private static KafkaConsumer<String, String> consumer() {
        Properties p = new Properties();
        p.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        p.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        p.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        p.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        p.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class);
        KafkaConsumer<String, String> c = new KafkaConsumer<>(p);
        c.subscribe(List.of(PaymentEvent.TOPIC));
        return c;
    }

    private static List<ConsumerRecord<String, String>> recordsFor(KafkaConsumer<String, String> c, String key) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        await().atMost(Duration.ofSeconds(30)).until(() -> {
            c.poll(Duration.ofMillis(300)).forEach(r -> {
                if (key.equals(r.key())) {
                    found.add(r);
                }
            });
            return !found.isEmpty();
        });
        return found;
    }

    @Test
    void capturedPayment_isPublishedKeyedByPaymentId_withCorrelationHeader() {
        ResponseEntity<Map> response = pay("corr-outbox-1");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String paymentId = (String) response.getBody().get("paymentId");

        try (KafkaConsumer<String, String> c = consumer()) {
            List<ConsumerRecord<String, String>> records = recordsFor(c, paymentId);
            ConsumerRecord<String, String> record = records.get(0);
            assertThat(record.value()).contains("PAYMENT_CAPTURED").contains(paymentId);
            assertThat(new String(record.headers().lastHeader(PaymentEvent.CORRELATION_ID_HEADER).value(),
                    StandardCharsets.UTF_8)).isEqualTo("corr-outbox-1");
        }

        await().atMost(Duration.ofSeconds(10)).until(() ->
                jdbc.queryForObject("SELECT count(*) FROM outbox WHERE processed AND published_at IS NOT NULL",
                        Integer.class) == 1);
    }

    @Test
    void rowCommittedWhilePublisherWasDown_isDeliveredLater() {
        // Simulates "DB committed, then the service died before publishing": the row exists,
        // nothing was sent. The running publisher must pick it up.
        UUID paymentId = UUID.randomUUID();
        String payload = """
                {"eventId":"%s","eventType":"PAYMENT_CAPTURED","paymentId":"%s","merchantOrderId":"ORD-CRASH",
                 "userId":"%s","amount":10.00,"currency":"USD","status":"CAPTURED","correlationId":"corr-crash",
                 "occurredAt":"2026-12-19T10:00:00Z"}
                """.formatted(UUID.randomUUID(), paymentId, UUID.randomUUID());
        jdbc.update("INSERT INTO outbox (event_type, aggregate_id, payload, processed, created_at) "
                + "VALUES ('PAYMENT_CAPTURED', ?, ?::jsonb, false, now())", paymentId, payload);

        try (KafkaConsumer<String, String> c = consumer()) {
            assertThat(recordsFor(c, paymentId.toString())).hasSize(1);
        }
    }
}
