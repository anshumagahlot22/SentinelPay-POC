package com.sentinelpay.common.dto;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;

/**
 * Standard error response body returned for all non-2xx API responses across SentinelPay services.
 *
 * @param timestamp     UTC timestamp when the error occurred
 * @param status        HTTP status code (e.g. 400, 401, 403, 404, 409, 500, 503)
 * @param errorCode     Machine-readable domain error code (e.g. IDEMPOTENCY_KEY_CONFLICT)
 * @param message       Human-readable error explanation
 * @param correlationId Distributed tracing correlation ID
 * @param path          Request URI path that resulted in this error
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(
        @JsonFormat(shape = JsonFormat.Shape.STRING, timezone = "UTC")
        Instant timestamp,
        int status,
        String errorCode,
        String message,
        String correlationId,
        String path
) {
    public static ApiError of(int status, String errorCode, String message, String correlationId, String path) {
        return new ApiError(Instant.now(), status, errorCode, message, correlationId, path);
    }
}
