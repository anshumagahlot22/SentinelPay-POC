package com.sentinelpay.bank.service;

import com.sentinelpay.bank.config.BankMode;
import com.sentinelpay.bank.config.MockBankProperties;
import com.sentinelpay.bank.dto.ChargeRequest;
import com.sentinelpay.bank.dto.ChargeResponse;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BankSimulatorTest {

    private BankSimulator bank(BankMode mode, Duration delay) {
        return new BankSimulator(new MockBankProperties(mode, delay));
    }

    private static ChargeRequest request(UUID paymentId, String cardToken) {
        return new ChargeRequest(paymentId, "order-1", new BigDecimal("49.99"), "USD", cardToken);
    }

    @Test
    void successModeApprovesWithAuthorizationCode() {
        BankSimulator bank = bank(BankMode.SUCCESS, Duration.ZERO);

        ChargeResponse response = bank.charge(request(UUID.randomUUID(), "tok_visa_4242"));

        assertThat(response.approved()).isTrue();
        assertThat(response.authorizationCode()).startsWith("AUTH-");
        assertThat(response.declineReason()).isNull();
        assertThat(bank.status().chargesApproved()).isEqualTo(1);
    }

    @Test
    void declineTokenIsDeclinedEvenInSuccessMode() {
        BankSimulator bank = bank(BankMode.SUCCESS, Duration.ZERO);

        ChargeResponse response = bank.charge(request(UUID.randomUUID(), "tok_decline_insufficient_funds"));

        assertThat(response.approved()).isFalse();
        assertThat(response.declineReason()).isEqualTo("Card declined");
        assertThat(bank.status().chargesDeclined()).isEqualTo(1);
    }

    @Test
    void declineModeDeclinesEveryCharge() {
        BankSimulator bank = bank(BankMode.DECLINE, Duration.ZERO);

        assertThat(bank.charge(request(UUID.randomUUID(), "tok_visa_4242")).approved()).isFalse();
    }

    @Test
    void downModeThrowsEvenForAPaymentDecidedEarlier() {
        BankSimulator bank = bank(BankMode.SUCCESS, Duration.ZERO);
        UUID paymentId = UUID.randomUUID();
        bank.charge(request(paymentId, "tok_visa_4242"));

        bank.changeBehavior(BankMode.DOWN, null);

        assertThatThrownBy(() -> bank.charge(request(paymentId, "tok_visa_4242")))
                .isInstanceOf(BankDownException.class);
    }

    @Test
    void samePaymentIdGetsTheSameAnswerAndIsChargedOnce() {
        BankSimulator bank = bank(BankMode.SUCCESS, Duration.ZERO);
        UUID paymentId = UUID.randomUUID();

        ChargeResponse first = bank.charge(request(paymentId, "tok_visa_4242"));
        ChargeResponse second = bank.charge(request(paymentId, "tok_visa_4242"));

        assertThat(second).isEqualTo(first);
        assertThat(bank.status().chargesApproved()).isEqualTo(1);
        assertThat(bank.status().replaysAnswered()).isEqualTo(1);
        assertThat(bank.status().requestsReceived()).isEqualTo(2);
    }

    @Test
    void earlierDecisionSurvivesAModeChange() {
        BankSimulator bank = bank(BankMode.SUCCESS, Duration.ZERO);
        UUID paymentId = UUID.randomUUID();
        ChargeResponse approved = bank.charge(request(paymentId, "tok_visa_4242"));

        bank.changeBehavior(BankMode.DECLINE, null);

        assertThat(bank.charge(request(paymentId, "tok_visa_4242"))).isEqualTo(approved);
    }

    @Test
    void concurrentCallsForOnePaymentChargeExactlyOnce() throws Exception {
        // SLOW mode with a short delay widens the window in which the calls overlap.
        BankSimulator bank = bank(BankMode.SLOW, Duration.ofMillis(100));
        UUID paymentId = UUID.randomUUID();
        int threads = 20;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ChargeResponse>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return bank.charge(request(paymentId, "tok_visa_4242"));
                }));
            }
            start.countDown();
            List<String> codes = new ArrayList<>();
            for (Future<ChargeResponse> f : futures) {
                codes.add(f.get().authorizationCode());
            }
            assertThat(codes).containsOnly(codes.get(0));
        } finally {
            pool.shutdownNow();
        }
        assertThat(bank.status().chargesApproved()).isEqualTo(1);
        assertThat(bank.status().replaysAnswered()).isEqualTo(threads - 1);
    }

    @Test
    void slowModeWaitsBeforeAnswering() {
        BankSimulator bank = bank(BankMode.SLOW, Duration.ofMillis(300));

        long started = System.nanoTime();
        bank.charge(request(UUID.randomUUID(), "tok_visa_4242"));
        long tookMs = Duration.ofNanos(System.nanoTime() - started).toMillis();

        assertThat(tookMs).isGreaterThanOrEqualTo(300);
    }

    @Test
    void resetForgetsDecisionsAndCounters() {
        BankSimulator bank = bank(BankMode.SUCCESS, Duration.ZERO);
        bank.charge(request(UUID.randomUUID(), "tok_visa_4242"));

        bank.reset();

        assertThat(bank.status().requestsReceived()).isZero();
        assertThat(bank.status().chargesApproved()).isZero();
    }
}
