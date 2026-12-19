package com.sentinelpay.payment.bank;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadFullException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.timelimiter.TimeLimiter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Wraps the bank call with Resilience4j. From the outside in:
 *
 * <pre>
 *   Retry → CircuitBreaker → Bulkhead → TimeLimiter → HTTP call
 * </pre>
 *
 * <ul>
 *   <li><b>Retry</b> (outermost): up to 3 attempts with exponential backoff, only for
 *       {@link BankUnavailableException} (5xx, connection refused). Never for a decline, which is
 *       a normal result and not an exception, and never for a {@link BankTimeoutException}.</li>
 *   <li><b>CircuitBreaker</b>: counts every attempt. When half of the last 10 calls failed it
 *       opens, and for 10s every call fails at once with {@link CallNotPermittedException}
 *       instead of waiting on a dead bank. Then it lets 3 trial calls through (HALF_OPEN).</li>
 *   <li><b>Bulkhead</b>: at most 10 bank calls at once, so a slow bank cannot use up every
 *       request thread of the service.</li>
 *   <li><b>TimeLimiter</b> (innermost): each attempt is cut off after 3s.</li>
 * </ul>
 *
 * <p>Retrying is safe from double charging because the bank is idempotent per paymentId: a
 * second attempt for the same payment gets the first decision back.
 *
 * <p>Whatever stops the call (open circuit, full bulkhead, timeout) surfaces as a
 * {@link BankUnavailableException}, which {@code PaymentService} turns into a FAILED payment
 * and a 503 for the client.
 */
public class ResilientBankClient implements BankClient {

    public static final String NAME = "bank";
    private static final Logger log = LoggerFactory.getLogger(ResilientBankClient.class);

    private final BankClient delegate;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final Bulkhead bulkhead;
    private final TimeLimiter timeLimiter;
    private final ExecutorService executor;

    public ResilientBankClient(BankClient delegate, CircuitBreaker circuitBreaker, Retry retry,
                               Bulkhead bulkhead, TimeLimiter timeLimiter, ExecutorService executor) {
        this.delegate = delegate;
        this.circuitBreaker = circuitBreaker;
        this.retry = retry;
        this.bulkhead = bulkhead;
        this.timeLimiter = timeLimiter;
        this.executor = executor;

        circuitBreaker.getEventPublisher().onStateTransition(e ->
                log.warn("Bank circuit breaker {} -> {}",
                        e.getStateTransition().getFromState(), e.getStateTransition().getToState()));
        retry.getEventPublisher().onRetry(e ->
                log.info("Retrying bank call (attempt {}): {}", e.getNumberOfRetryAttempts() + 1,
                        e.getLastThrowable() == null ? "" : e.getLastThrowable().getMessage()));
        bulkhead.getEventPublisher().onCallRejected(e -> log.warn("Bank bulkhead full: call rejected"));
    }

    @Override
    public BankChargeResult charge(BankChargeRequest request) {
        Map<String, String> mdc = MDC.getCopyOfContextMap();
        // Built inside out: the time-limited call, then bulkhead, circuit breaker and retry.
        Supplier<BankChargeResult> decorated = () -> callWithTimeLimit(request, mdc);
        decorated = Bulkhead.decorateSupplier(bulkhead, decorated);
        decorated = CircuitBreaker.decorateSupplier(circuitBreaker, decorated);
        decorated = Retry.decorateSupplier(retry, decorated);
        try {
            return decorated.get();
        } catch (CallNotPermittedException e) {
            throw new BankUnavailableException("Bank circuit breaker is OPEN; not calling the bank", e);
        } catch (BulkheadFullException e) {
            throw new BankUnavailableException("Too many bank calls in progress; try again shortly", e);
        }
    }

    private BankChargeResult callWithTimeLimit(BankChargeRequest request, Map<String, String> mdc) {
        try {
            return timeLimiter.executeFutureSupplier(() -> executor.submit(() -> {
                // The call runs on another thread: carry the correlation ID over for its logs.
                if (mdc != null) {
                    MDC.setContextMap(mdc);
                }
                try {
                    return delegate.charge(request);
                } finally {
                    MDC.clear();
                }
            }));
        } catch (TimeoutException e) {
            throw new BankTimeoutException("Bank did not answer within "
                    + timeLimiter.getTimeLimiterConfig().getTimeoutDuration().toMillis() + " ms", e);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new BankUnavailableException("Bank call failed: " + cause.getMessage(), cause);
        }
    }

    public CircuitBreaker.State circuitState() {
        return circuitBreaker.getState();
    }
}
