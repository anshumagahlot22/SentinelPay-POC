package com.sentinelpay.common.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ApiErrorTest {

    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.registerModule(new JavaTimeModule());
        objectMapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Test
    @DisplayName("Should create ApiError using static factory method")
    void shouldCreateApiErrorUsingFactoryMethod() {
        Instant before = Instant.now();
        ApiError error = ApiError.of(409, "IDEMPOTENCY_KEY_CONFLICT", "Key reused", "corr-123", "/api/v1/payments");
        Instant after = Instant.now();

        assertThat(error.status()).isEqualTo(409);
        assertThat(error.errorCode()).isEqualTo("IDEMPOTENCY_KEY_CONFLICT");
        assertThat(error.message()).isEqualTo("Key reused");
        assertThat(error.correlationId()).isEqualTo("corr-123");
        assertThat(error.path()).isEqualTo("/api/v1/payments");
        assertThat(error.timestamp()).isBetween(before, after);
    }

    @Test
    @DisplayName("Should serialize and deserialize ApiError to/from JSON correctly")
    void shouldSerializeAndDeserializeJson() throws Exception {
        Instant now = Instant.parse("2026-08-20T10:15:30Z");
        ApiError error = new ApiError(now, 401, "INVALID_TOKEN", "Token expired", "corr-456", "/api/v1/auth/me");

        String json = objectMapper.writeValueAsString(error);

        assertThat(json).contains("\"status\":401");
        assertThat(json).contains("\"errorCode\":\"INVALID_TOKEN\"");
        assertThat(json).contains("\"message\":\"Token expired\"");
        assertThat(json).contains("\"correlationId\":\"corr-456\"");
        assertThat(json).contains("\"path\":\"/api/v1/auth/me\"");
        assertThat(json).contains("\"2026-08-20T10:15:30Z\"");

        ApiError deserialized = objectMapper.readValue(json, ApiError.class);
        assertThat(deserialized).isEqualTo(error);
    }
}
