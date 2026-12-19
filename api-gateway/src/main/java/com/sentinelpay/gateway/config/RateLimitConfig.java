package com.sentinelpay.gateway.config;

import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.security.Principal;

/**
 * Who a rate-limit bucket belongs to.
 *
 * <ul>
 *   <li>Signed-in requests are keyed by the userId from the verified token, so one user gets one
 *       bucket whatever IP or token they use.</li>
 *   <li>Anonymous requests (login, register, refresh) are keyed by the client's IP, which also
 *       slows down password guessing. Only the socket address is used: an
 *       {@code X-Forwarded-For} header is written by the client and would let anyone pick a
 *       fresh bucket per request.</li>
 * </ul>
 */
@Configuration
public class RateLimitConfig {

    @Bean
    @Primary
    public KeyResolver userOrIpKeyResolver() {
        return exchange -> exchange.getPrincipal()
                .map(Principal::getName)
                .map(userId -> "user:" + userId)
                .switchIfEmpty(Mono.fromSupplier(() -> {
                    InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
                    String ip = remote != null && remote.getAddress() != null
                            ? remote.getAddress().getHostAddress()
                            : "unknown";
                    return "ip:" + ip;
                }));
    }
}
