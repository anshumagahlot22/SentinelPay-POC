package com.sentinelpay.payment.bank;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

/**
 * Real Resilience4j objects (same shape as application.yml, shorter waits) around a stub bank.
 */
class ResilientBankClientTest {

    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final StubBank bank = new StubBank();

    private final CircuitBreaker circuitBreaker = CircuitBreaker.of("bank", CircuitBreakerConfig.custom()
            .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
            .slidingWindowSize(10)
            .minimumNumberOfCalls(5)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofMillis(300))
            .permittedNumberOfCallsInHalfOpenState(3)
            .recordExceptions(BankUnavailableException.class)
            .ignoreExceptions(IllegalStateException.class, BulkheadFullException.class)
            .build());
    private final Retry retry = Retry.of("bank", RetryConfig.custom()
            .maxAttempts(3)
            .waitDuration(Duration.ofMillis(10))
            .retryExceptions(BankUnavailableException.class)
            .ignoreExceptions(BankTimeoutException.class)
            .build());
    private final Bulkhead bulkhead = Bulkhead.of("bank", BulkheadConfig.custom()
            .maxConcurrentCalls(2)
            .maxWaitDuration(Duration.ZERO)
            .build());
    private final TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom()
            .timeoutDuration(Duration.ofMillis(300))
            .cancelRunningFuture(true)
            .build());

    private final ResilientBankClient client =
            new ResilientBankClient(bank, circuitBreaker, retry, bulkhead, timeLimiter, executor);

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
    }

    private static BankChargeRequest request() {
        return new BankChargeRequest(UUID.randomUUID(), "ORD-1", new BigDecimal("10.00"), "USD", "tok_1");
    }

    @Test
    void approvedCall_passesThroughOnce() {
        bank.mode = Mode.APPROVE;

        assertThat(client.charge(request()).approved()).isTrue();
        assertThat(bank.calls.get()).isEqualTo(1);
    }

    @Test
    void decline_isNeverRetried_andDoesNotCountAsFailure() {
        bank.mode = Mode.DECLINE;

        for (int i = 0; i < 6; i++) {
            BankChargeResult result = client.charge(request());
            assertThat(result.approved()).isFalse();
        }

        assertThat(bank.calls.get()).isEqualTo(6);       // one bank call per payment, no retries
        assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    void transientError_isRetriedThenSucceeds() {
        bank.mode = Mode.FAIL_TWICE_THEN_APPROVE;

        assertThat(client.charge(request()).approved()).isTrue();
        assertThat(bank.calls.get()).isEqualTo(3);
    }

    @Test
    void badRequest_isNotRetried_andNotCountedByTheBreaker() {
        bank.mode = Mode.BAD_REQUEST;

        assertThatThrownBy(() -> client.charge(request())).isInstanceOf(IllegalStateException.class);
        assertThat(bank.calls.get()).isEqualTo(1);
        assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isZero();
    }

    @Test
    void slowBank_isCutOffByTheTimeLimiter_andNotRetried() {
        bank.mode = Mode.SLOW;

        long start = System.nanoTime();
        assertThatThrownBy(() -> client.charge(request())).isInstanceOf(BankTimeoutException.class);
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

        assertThat(tookMs).isLessThan(1_000);            // cut at 300ms, not the bank's 5s
        assertThat(bank.calls.get()).isEqualTo(1);       // a timeout is not retried
        assertThat(circuitBreaker.getMetrics().getNumberOfFailedCalls()).isEqualTo(1);
    }

    @Test
    void circuitBreaker_goesClosedOpenHalfOpenClosed() {
        bank.mode = Mode.FAIL;

        // 2 payments x 3 attempts = 6 failed calls: over the 50% threshold after 5 calls.
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> client.charge(request())).isInstanceOf(BankUnavailableException.class);
        }
        assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        // While OPEN: fail fast, the bank is not called at all.
        int callsWhenOpened = bank.calls.get();
        long start = System.nanoTime();
        assertThatThrownBy(() -> client.charge(request()))
                .isInstanceOf(BankUnavailableException.class)
                .hasMessageContaining("OPEN");
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)).isLessThan(100);
        assertThat(bank.calls.get()).isEqualTo(callsWhenOpened);

        // The bank recovers; after the open wait the breaker lets trial calls through.
        bank.mode = Mode.APPROVE;
        await().atMost(Duration.ofSeconds(2)).untilAsserted(() -> {
            circuitBreaker.tryAcquirePermission();     // moves OPEN -> HALF_OPEN once the wait is over
            circuitBreaker.releasePermission();
            assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.HALF_OPEN);
        });
        for (int i = 0; i < 3; i++) {
            assertThat(client.charge(request()).approved()).isTrue();
        }
        assertThat(circuitBreaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
    }

    @Test
    void bulkhead_capsConcurrentBankCalls() throws Exception {
        bank.mode = Mode.BLOCK;
        // A longer time limit here, so the two blocked calls are still in flight for the check.
        ResilientBankClient client = new ResilientBankClient(bank, circuitBreaker, retry, bulkhead,
                TimeLimiter.of(Duration.ofSeconds(5)), executor);
        List<Future<?>> inFlight = new ArrayList<>();
        try (ExecutorService callers = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 2; i++) {
                inFlight.add(callers.submit(() -> client.charge(request())));
            }
            await().atMost(Duration.ofSeconds(2)).until(() -> bank.calls.get() == 2);

            // A third concurrent call is turned away at once instead of queueing up a thread.
            assertThatThrownBy(() -> client.charge(request()))
                    .isInstanceOf(BankUnavailableException.class)
                    .hasMessageContaining("Too many bank calls");
            assertThat(bank.calls.get()).isEqualTo(2);
            // A rejection is our own load shedding, not a bank result: the breaker must not count it.
            assertThat(circuitBreaker.getMetrics().getNumberOfBufferedCalls()).isZero();

            bank.release.countDown();
            for (Future<?> f : inFlight) {
                f.get(2, TimeUnit.SECONDS);
            }
        }
    }

    enum Mode { APPROVE, DECLINE, FAIL, FAIL_TWICE_THEN_APPROVE, BAD_REQUEST, SLOW, BLOCK }

    static class StubBank implements BankClient {
        volatile Mode mode = Mode.APPROVE;
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public BankChargeResult charge(BankChargeRequest request) {
            int n = calls.incrementAndGet();
            switch (mode) {
                case DECLINE -> {
                    return BankChargeResult.declined("Card declined");
                }
                case FAIL -> throw new BankUnavailableException("Bank returned HTTP 503");
                case FAIL_TWICE_THEN_APPROVE -> {
                    if (n <= 2) {
                        throw new BankUnavailableException("Bank returned HTTP 503");
                    }
                    return BankChargeResult.approved("AUTH-OK");
                }
                case BAD_REQUEST -> throw new IllegalStateException("Bank rejected the request with HTTP 400");
                case SLOW -> {
                    sleep(5_000);
                    return BankChargeResult.approved("AUTH-LATE");
                }
                case BLOCK -> {
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return BankChargeResult.approved("AUTH-BLOCKED");
                }
                default -> {
                    return BankChargeResult.approved("AUTH-" + n);
                }
            }
        }

        private static void sleep(long ms) {
            try {
                Thread.sleep(ms);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
