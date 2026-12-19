package com.sentinelpay.gateway.error;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.util.concurrent.TimeoutException;

/**
 * Turns failures inside the gateway (no route, a downstream service that is down or too slow)
 * into ApiError bodies. Runs before Spring Boot's default handler, which has order -1.
 */
@Component
@Order(-2)
public class GatewayErrorHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorHandler.class);

    private final ApiErrorWriter writer;

    public GatewayErrorHandler(ApiErrorWriter writer) {
        this.writer = writer;
    }

    @Override
    @NonNull
    public Mono<Void> handle(@NonNull ServerWebExchange exchange, @NonNull Throwable ex) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(ex);
        }
        // Refused connection, or a service name that does not resolve (its container is not up).
        if (hasCause(ex, ConnectException.class) || hasCause(ex, UnknownHostException.class)) {
            log.warn("Downstream unreachable for {}: {}", exchange.getRequest().getPath(), ex.getMessage());
            return writer.write(exchange, HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                    "The service behind this path is unavailable; try again shortly");
        }
        if (hasCause(ex, TimeoutException.class)) {
            log.warn("Downstream timed out for {}", exchange.getRequest().getPath());
            return writer.write(exchange, HttpStatus.GATEWAY_TIMEOUT, "GATEWAY_TIMEOUT",
                    "The service behind this path did not answer in time");
        }
        if (ex instanceof ResponseStatusException rse) {
            HttpStatusCode code = rse.getStatusCode();
            HttpStatus status = HttpStatus.resolve(code.value());
            if (status == HttpStatus.NOT_FOUND) {
                return writer.write(exchange, status, "NOT_FOUND", "No route for this path");
            }
            if (status == HttpStatus.GATEWAY_TIMEOUT) {
                return writer.write(exchange, status, "GATEWAY_TIMEOUT",
                        "The service behind this path did not answer in time");
            }
            if (status != null && status.is4xxClientError()) {
                return writer.write(exchange, status, status.name(), status.getReasonPhrase());
            }
            if (status == HttpStatus.SERVICE_UNAVAILABLE) {
                return writer.write(exchange, status, "SERVICE_UNAVAILABLE",
                        "The service behind this path is unavailable; try again shortly");
            }
        }
        log.error("Unexpected gateway error on {}", exchange.getRequest().getPath(), ex);
        return writer.write(exchange, HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR", "An unexpected error occurred");
    }

    private static boolean hasCause(Throwable ex, Class<? extends Throwable> type) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            if (type.isInstance(t)) {
                return true;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
    }
}
