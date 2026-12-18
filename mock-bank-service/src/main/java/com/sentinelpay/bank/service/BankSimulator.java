package com.sentinelpay.bank.service;

import com.sentinelpay.bank.config.BankMode;
import com.sentinelpay.bank.config.MockBankProperties;
import com.sentinelpay.bank.dto.BankStatusResponse;
import com.sentinelpay.bank.dto.ChargeRequest;
import com.sentinelpay.bank.dto.ChargeResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Decides how the mock bank answers a charge.
 *
 * <p><b>Idempotent by paymentId.</b> The first decision for a paymentId is stored and every later
 * call with the same paymentId gets that same answer, without charging again. That mirrors how
 * real card networks treat a repeated reference, and it is what lets payment-service retry a
 * timed-out call safely.
 *
 * <p>Card tokens that start with {@code tok_decline} are always declined, so a decline can be
 * demonstrated without switching the whole bank into DECLINE mode.
 */
@Service
public class BankSimulator {

    private static final Logger log = LoggerFactory.getLogger(BankSimulator.class);
    static final String DECLINE_TOKEN_PREFIX = "tok_decline";

    private final Map<UUID, ChargeResponse> decisions = new ConcurrentHashMap<>();
    private final AtomicLong requestsReceived = new AtomicLong();
    private final AtomicLong chargesApproved = new AtomicLong();
    private final AtomicLong chargesDeclined = new AtomicLong();
    private final AtomicLong replaysAnswered = new AtomicLong();

    private volatile BankMode mode;
    private volatile Duration delay;

    public BankSimulator(MockBankProperties properties) {
        this.mode = properties.mode();
        this.delay = properties.delay();
    }

    public ChargeResponse charge(ChargeRequest request) {
        requestsReceived.incrementAndGet();
        BankMode current = mode;

        // A bank that is down answers nothing, not even replays.
        if (current == BankMode.DOWN) {
            log.warn("DOWN mode: refusing charge for paymentId={}", request.paymentId());
            throw new BankDownException();
        }

        ChargeResponse earlier = decisions.get(request.paymentId());
        if (earlier != null) {
            replaysAnswered.incrementAndGet();
            log.info("Replay for paymentId={}: returning the earlier answer (approved={})",
                    request.paymentId(), earlier.approved());
            return earlier;
        }

        if (current == BankMode.SLOW) {
            pause(delay);
        }

        ChargeResponse decision = decide(request, current);
        ChargeResponse winner = decisions.putIfAbsent(request.paymentId(), decision);
        if (winner != null) {
            // Two calls for the same paymentId raced; the first one stored wins, nothing is charged twice.
            replaysAnswered.incrementAndGet();
            return winner;
        }
        if (decision.approved()) {
            chargesApproved.incrementAndGet();
        } else {
            chargesDeclined.incrementAndGet();
        }
        log.info("Charge decided for {}: approved={}", request, decision.approved());
        return decision;
    }

    private ChargeResponse decide(ChargeRequest request, BankMode current) {
        if (current == BankMode.DECLINE) {
            return ChargeResponse.declined(request.paymentId(), "Declined by issuer");
        }
        if (request.cardToken().toLowerCase(Locale.ROOT).startsWith(DECLINE_TOKEN_PREFIX)) {
            return ChargeResponse.declined(request.paymentId(), "Card declined");
        }
        String authCode = "AUTH-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        return ChargeResponse.approved(request.paymentId(), authCode);
    }

    private static void pause(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public void changeBehavior(BankMode newMode, Long delayMs) {
        this.mode = newMode;
        if (delayMs != null) {
            this.delay = Duration.ofMillis(delayMs);
        }
        log.warn("Mock bank behaviour changed: mode={}, delay={}ms", mode, delay.toMillis());
    }

    /** Forgets all decisions and counters. Used between demo runs and tests. */
    public void reset() {
        decisions.clear();
        requestsReceived.set(0);
        chargesApproved.set(0);
        chargesDeclined.set(0);
        replaysAnswered.set(0);
    }

    public BankStatusResponse status() {
        return new BankStatusResponse(mode, delay.toMillis(), requestsReceived.get(),
                chargesApproved.get(), chargesDeclined.get(), replaysAnswered.get());
    }
}
