package com.sentinelpay.payment.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

/**
 * Ensures every incoming request carries a correlation ID in SLF4J MDC and the response header.
 * Runs at highest precedence so downstream security filters and exception handlers have the correlation ID.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String CORRELATION_ID_HEADER = "X-Correlation-Id";
    public static final String CORRELATION_ID_MDC_KEY = "correlationId";

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain)
            throws ServletException, IOException {

        String correlationId = resolveOrGenerateCorrelationId(request);
        MDC.put(CORRELATION_ID_MDC_KEY, correlationId);
        request.setAttribute(CORRELATION_ID_MDC_KEY, correlationId);
        response.setHeader(CORRELATION_ID_HEADER, correlationId);

        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(CORRELATION_ID_MDC_KEY);
        }
    }

    private String resolveOrGenerateCorrelationId(HttpServletRequest request) {
        String header = request.getHeader(CORRELATION_ID_HEADER);
        return StringUtils.hasText(header) ? header.trim() : UUID.randomUUID().toString();
    }

    /**
     * Resolves the active correlation ID from MDC, falling back to the request header or "N/A".
     */
    /**
     * Returns the correlation ID for the CURRENT REQUEST THREAD.
     *
     * <p>Only valid when called from within the filter chain (controllers, services invoked
     * synchronously). For async / {@code @Async} / {@code @Scheduled} contexts, pass the
     * correlation ID explicitly as a parameter — the MDC and request attributes are not
     * guaranteed to be present on those threads.
     */
    public static String currentCorrelationId(HttpServletRequest request) {
        String mdcValue = MDC.get(CORRELATION_ID_MDC_KEY);
        if (StringUtils.hasText(mdcValue)) {
            return mdcValue;
        }
        if (request != null) {
            Object attr = request.getAttribute(CORRELATION_ID_MDC_KEY);
            if (attr instanceof String str && StringUtils.hasText(str)) {
                return str;
            }
            String header = request.getHeader(CORRELATION_ID_HEADER);
            if (StringUtils.hasText(header)) {
                return header.trim();
            }
        }
        return "N/A";
    }
}
