package com.sentinelpay.gateway.filter;

import com.sentinelpay.gateway.error.ApiErrorWriter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.http.server.reactive.ServerHttpResponseDecorator;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Spring Cloud Gateway's {@code RequestRateLimiter} answers a refused request with status 429 and
 * an empty body. This filter wraps the response so that such a 429 carries the shared ApiError
 * body ({@code RATE_LIMIT_EXCEEDED}), like every other error. The X-RateLimit-* headers the
 * limiter sets are kept.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class RateLimitResponseWebFilter implements WebFilter {

    private final ApiErrorWriter writer;

    public RateLimitResponseWebFilter(ApiErrorWriter writer) {
        this.writer = writer;
    }

    @Override
    @NonNull
    public Mono<Void> filter(@NonNull ServerWebExchange exchange, @NonNull WebFilterChain chain) {
        ServerHttpResponse original = exchange.getResponse();
        ServerHttpResponseDecorator decorated = new ServerHttpResponseDecorator(original) {
            @Override
            @NonNull
            public Mono<Void> setComplete() {
                if (HttpStatus.TOO_MANY_REQUESTS.equals(getStatusCode()) && !isCommitted()) {
                    getHeaders().set("Retry-After", "1");
                    return writer.write(exchange, getDelegate(), HttpStatus.TOO_MANY_REQUESTS,
                            "RATE_LIMIT_EXCEEDED", "Too many requests; slow down and retry shortly");
                }
                return super.setComplete();
            }
        };
        return chain.filter(exchange.mutate().response(decorated).build());
    }
}
