package com.sentinelpay.gateway.filter;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Gives every request a correlation ID before anything else runs.
 *
 * <p>It is a {@link WebFilter}, not a gateway {@code GlobalFilter}, on purpose: Spring Security
 * is also a WebFilter and runs before the gateway's routing filters, so a GlobalFilter would be
 * too late to put the ID on a 401 or 403 that the gateway itself returns.
 *
 * <ul>
 *   <li>A client-sent {@code X-Correlation-Id} is kept if it looks sane (letters, digits, dashes,
 *       up to 64 characters). Anything else is replaced, so a client cannot push arbitrary text
 *       into every downstream log line (log injection).</li>
 *   <li>The ID is set on the request forwarded downstream, on the response, and as an exchange
 *       attribute for the gateway's own error bodies.</li>
 *   <li>The client's {@code Cookie} and {@code X-Forwarded-For} headers are dropped, so a client
 *       cannot spoof its IP for the rate limiter or leak cookies to downstream services.</li>
 * </ul>
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdWebFilter implements WebFilter {

    public static final String HEADER = "X-Correlation-Id";
    public static final String ATTRIBUTE = CorrelationIdWebFilter.class.getName() + ".id";
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9-]{1,64}$");

    @Override
    @NonNull
    public Mono<Void> filter(@NonNull ServerWebExchange exchange, @NonNull WebFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(HEADER);
        String correlationId = incoming != null && SAFE_ID.matcher(incoming).matches()
                ? incoming
                : UUID.randomUUID().toString();

        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(h -> {
                    h.set(HEADER, correlationId);
                    // Downstream services never see the client's cookies or its own forwarding
                    // hints. Stripped here, on the one writable copy of the headers, because the
                    // gateway's RemoveRequestHeader filter fails on headers that were already
                    // mutated by a WebFilter (they come back read-only).
                    h.remove(HttpHeaders.COOKIE);
                    h.remove("X-Forwarded-For");
                })
                .build();
        ServerWebExchange mutated = exchange.mutate().request(request).build();
        mutated.getAttributes().put(ATTRIBUTE, correlationId);
        mutated.getResponse().getHeaders().set(HEADER, correlationId);
        return chain.filter(mutated);
    }

    /** The correlation ID of this exchange, or null if the filter has not run. */
    public static String of(ServerWebExchange exchange) {
        return exchange.getAttribute(ATTRIBUTE);
    }
}
