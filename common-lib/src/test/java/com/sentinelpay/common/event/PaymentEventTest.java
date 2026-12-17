package com.sentinelpay.common.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentEventTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void roundTripsThroughJsonWithoutLosingMoneyPrecision() throws Exception {
        PaymentEvent event = new PaymentEvent(UUID.randomUUID(), PaymentEvent.PAYMENT_CAPTURED,
                UUID.randomUUID(), "ORD-1", UUID.randomUUID().toString(),
                new BigDecimal("249.9900"), "USD", "CAPTURED", "corr-1",
                Instant.parse("2026-12-17T10:00:00Z"));

        String json = mapper.writeValueAsString(event);
        PaymentEvent back = mapper.readValue(json, PaymentEvent.class);

        assertThat(back).isEqualTo(event);
        assertThat(json).contains("\"occurredAt\":\"2026-12-17T10:00:00Z\"");
    }

    @Test
    void rejectsMissingDedupeKey() {
        assertThatThrownBy(() -> new PaymentEvent(null, PaymentEvent.PAYMENT_CAPTURED, UUID.randomUUID(),
                "ORD-1", "u", BigDecimal.ONE, "USD", "CAPTURED", "c", Instant.now()))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("eventId");
    }
}
