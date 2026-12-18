package com.sentinelpay.ledger.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinelpay.common.event.PaymentEvent;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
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
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.containers.KafkaContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

import javax.crypto.SecretKey;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * The ledger against a real Kafka broker and a real PostgreSQL (Testcontainers): consumer
 * idempotency, the dead-letter topic, the append-only guard and the secured read API.
 */
@Testcontainers
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "jwt.secret=" + LedgerIntegrationTest.SECRET,
        "ledger.kafka.retry-interval=100ms",
        "ledger.kafka.max-retries=2"
})
class LedgerIntegrationTest {

    static final String SECRET = "ledger-integration-test-secret-key-of-256-bits";
    private static final SecretKey KEY = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
    private static final String TOPIC = PaymentEvent.TOPIC;

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    @ServiceConnection
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("confluentinc/cp-kafka:7.5.0"));

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TestRestTemplate rest;

    @BeforeEach
    void cleanLedger() {
        // TRUNCATE is not blocked by the append-only trigger (it guards UPDATE and DELETE only).
        jdbcTemplate.execute("TRUNCATE ledger_entries");
    }

    private static PaymentEvent event(UUID paymentId, String type, String amount) {
        return new PaymentEvent(UUID.randomUUID(), type, paymentId, "order-" + paymentId.toString().substring(0, 6),
                UUID.randomUUID().toString(), new BigDecimal(amount), "USD", "CAPTURED",
                "corr-" + UUID.randomUUID(), Instant.now());
    }

    private void publish(PaymentEvent event) throws Exception {
        ProducerRecord<String, String> record = new ProducerRecord<>(TOPIC, event.paymentId().toString(),
                objectMapper.writeValueAsString(event));
        record.headers().add(PaymentEvent.CORRELATION_ID_HEADER, event.correlationId().getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(record).get();
    }

    private int entriesFor(UUID paymentId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries WHERE payment_id = ?",
                Integer.class, paymentId);
    }

    private int entriesWithEvent(UUID eventId) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM ledger_entries WHERE event_id = ?",
                Integer.class, eventId);
    }

    @Test
    void capturedEventIsAppendedOnceWithItsCorrelationId() throws Exception {
        PaymentEvent captured = event(UUID.randomUUID(), PaymentEvent.PAYMENT_CAPTURED, "249.99");

        publish(captured);

        await().atMost(Duration.ofSeconds(20)).until(() -> entriesFor(captured.paymentId()) == 1);
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT entry_type, amount, currency, correlation_id FROM ledger_entries WHERE event_id = ?",
                captured.eventId());
        assertThat(row.get("entry_type")).isEqualTo("CHARGE");
        assertThat((BigDecimal) row.get("amount")).isEqualByComparingTo("249.99");
        assertThat(row.get("currency")).isEqualTo("USD");
        assertThat(row.get("correlation_id")).isEqualTo(captured.correlationId());
    }

    @Test
    void duplicateEventCreatesNoSecondEntry() throws Exception {
        UUID paymentId = UUID.randomUUID();
        PaymentEvent captured = event(paymentId, PaymentEvent.PAYMENT_CAPTURED, "50.00");

        // Same eventId three times: what a producer retry or a consumer rebalance redelivery looks like.
        publish(captured);
        publish(captured);
        publish(captured);
        // A later event on the same partition (same key) proves the duplicates were consumed, not still pending.
        PaymentEvent marker = event(paymentId, PaymentEvent.PAYMENT_REFUNDED, "1.00");
        publish(marker);

        await().atMost(Duration.ofSeconds(20)).until(() -> entriesWithEvent(marker.eventId()) == 1);
        assertThat(entriesWithEvent(captured.eventId())).isEqualTo(1);
        assertThat(entriesFor(paymentId)).isEqualTo(2);
    }

    @Test
    void refundIsStoredAsNegativeAndTheBalanceAddsUp() throws Exception {
        UUID paymentId = UUID.randomUUID();
        publish(event(paymentId, PaymentEvent.PAYMENT_CAPTURED, "100.00"));
        publish(event(paymentId, PaymentEvent.PAYMENT_REFUNDED, "60.00"));
        publish(event(paymentId, PaymentEvent.PAYMENT_REFUNDED, "40.00"));

        await().atMost(Duration.ofSeconds(20)).until(() -> entriesFor(paymentId) == 3);
        BigDecimal balance = jdbcTemplate.queryForObject(
                "SELECT sum(amount) FROM ledger_entries WHERE payment_id = ?", BigDecimal.class, paymentId);
        assertThat(balance).isEqualByComparingTo("0");
    }

    @Test
    void declinedEventWritesNothing() throws Exception {
        UUID paymentId = UUID.randomUUID();
        publish(event(paymentId, PaymentEvent.PAYMENT_DECLINED, "10.00"));
        PaymentEvent marker = event(paymentId, PaymentEvent.PAYMENT_CAPTURED, "5.00");
        publish(marker);

        await().atMost(Duration.ofSeconds(20)).until(() -> entriesWithEvent(marker.eventId()) == 1);
        assertThat(entriesFor(paymentId)).isEqualTo(1);
    }

    @Test
    void poisonMessageGoesToTheDeadLetterTopicAndTheConsumerKeepsGoing() throws Exception {
        UUID paymentId = UUID.randomUUID();
        String poison = "{\"eventType\":\"PAYMENT_CAPTURED\",\"this is\":\"not a payment event\"";
        kafkaTemplate.send(TOPIC, paymentId.toString(), poison).get();
        PaymentEvent next = event(paymentId, PaymentEvent.PAYMENT_CAPTURED, "12.34");
        publish(next);

        // The good event behind the poison one on the same partition still gets through.
        await().atMost(Duration.ofSeconds(20)).until(() -> entriesWithEvent(next.eventId()) == 1);

        Properties props = new Properties();
        props.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, kafka.getBootstrapServers());
        props.put(ConsumerConfig.GROUP_ID_CONFIG, "dlt-check-" + UUID.randomUUID());
        props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(TOPIC + ".DLT"));
            boolean found = false;
            long deadline = System.currentTimeMillis() + 20_000;
            while (!found && System.currentTimeMillis() < deadline) {
                ConsumerRecords<String, String> records = consumer.poll(Duration.ofMillis(500));
                for (ConsumerRecord<String, String> r : records) {
                    if (poison.equals(r.value())) {
                        found = true;
                        assertThat(r.key()).isEqualTo(paymentId.toString());
                        assertThat(r.headers().lastHeader("kafka_dlt-exception-fqcn")).isNotNull();
                    }
                }
            }
            assertThat(found).as("poison message on the DLT").isTrue();
        }
    }

    @Test
    void ledgerRowsCannotBeUpdatedOrDeleted() throws Exception {
        PaymentEvent captured = event(UUID.randomUUID(), PaymentEvent.PAYMENT_CAPTURED, "10.00");
        publish(captured);
        await().atMost(Duration.ofSeconds(20)).until(() -> entriesWithEvent(captured.eventId()) == 1);

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE ledger_entries SET amount = 1 WHERE event_id = ?", captured.eventId()))
                .hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM ledger_entries WHERE event_id = ?", captured.eventId()))
                .hasMessageContaining("append-only");
    }

    // ---- Read API -------------------------------------------------------------------------------

    private static String token(String role) {
        return Jwts.builder()
                .subject(role.toLowerCase())
                .claim("userId", UUID.randomUUID().toString())
                .claim("roles", List.of("ROLE_" + role))
                .issuedAt(new Date())
                .expiration(Date.from(Instant.now().plusSeconds(600)))
                .signWith(KEY, Jwts.SIG.HS256)
                .compact();
    }

    private ResponseEntity<String> getEntries(String query, String bearer) {
        HttpHeaders headers = new HttpHeaders();
        if (bearer != null) {
            headers.setBearerAuth(bearer);
        }
        return rest.exchange("/api/v1/ledger/entries" + query, HttpMethod.GET, new HttpEntity<>(headers), String.class);
    }

    @Test
    void readApiRequiresAToken() {
        ResponseEntity<String> response = getEntries("", null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(response.getBody()).contains("AUTHENTICATION_REQUIRED");
    }

    @Test
    void readApiIsForbiddenToUsers() {
        ResponseEntity<String> response = getEntries("", token("USER"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(response.getBody()).contains("ACCESS_DENIED");
    }

    @Test
    void adminSeesEntriesOfAPaymentInOrder() throws Exception {
        UUID paymentId = UUID.randomUUID();
        publish(event(paymentId, PaymentEvent.PAYMENT_CAPTURED, "80.00"));
        await().atMost(Duration.ofSeconds(20)).until(() -> entriesFor(paymentId) == 1);
        publish(event(paymentId, PaymentEvent.PAYMENT_REFUNDED, "30.00"));
        await().atMost(Duration.ofSeconds(20)).until(() -> entriesFor(paymentId) == 2);

        ResponseEntity<String> response = getEntries("?paymentId=" + paymentId, token("ADMIN"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var body = objectMapper.readTree(response.getBody());
        assertThat(body.get("totalElements").asInt()).isEqualTo(2);
        assertThat(body.get("content").get(0).get("entryType").asText()).isEqualTo("CHARGE");
        assertThat(body.get("content").get(0).get("amount").decimalValue()).isEqualByComparingTo("80.00");
        assertThat(body.get("content").get(1).get("entryType").asText()).isEqualTo("REFUND");
        assertThat(body.get("content").get(1).get("amount").decimalValue()).isEqualByComparingTo("-30.00");
    }

    @Test
    void invalidPageSizeIsRejected() {
        ResponseEntity<String> response = getEntries("?size=500", token("ADMIN"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}
