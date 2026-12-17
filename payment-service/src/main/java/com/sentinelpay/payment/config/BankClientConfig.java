package com.sentinelpay.payment.config;

import com.sentinelpay.payment.security.CorrelationIdFilter;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.ClientHttpRequestFactories;
import org.springframework.boot.web.client.ClientHttpRequestFactorySettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

import java.time.Duration;

/**
 * HTTP client for the bank. Connect/read timeouts stop a hung socket from holding a thread
 * forever. The request carries the caller's correlation ID so one payment can be traced into
 * the bank's logs.
 */
@Configuration
public class BankClientConfig {

    @Bean
    public RestClient bankRestClient(RestClient.Builder builder,
                                     @Value("${bank.base-url}") String baseUrl,
                                     @Value("${bank.connect-timeout:2s}") Duration connectTimeout,
                                     @Value("${bank.read-timeout:10s}") Duration readTimeout) {
        ClientHttpRequestFactorySettings settings = ClientHttpRequestFactorySettings.DEFAULTS
                .withConnectTimeout(connectTimeout)
                .withReadTimeout(readTimeout);
        return builder
                .baseUrl(baseUrl)
                .requestFactory(ClientHttpRequestFactories.get(settings))
                .requestInterceptor((request, body, execution) -> {
                    String correlationId = MDC.get(CorrelationIdFilter.CORRELATION_ID_MDC_KEY);
                    if (correlationId != null) {
                        request.getHeaders().set(CorrelationIdFilter.CORRELATION_ID_HEADER, correlationId);
                    }
                    return execution.execute(request, body);
                })
                .build();
    }
}
