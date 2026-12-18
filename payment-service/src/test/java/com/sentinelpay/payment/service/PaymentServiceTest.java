package com.sentinelpay.payment.service;

import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.payment.bank.BankChargeRequest;
import com.sentinelpay.payment.bank.BankChargeResult;
import com.sentinelpay.payment.bank.BankClient;
import com.sentinelpay.payment.bank.BankUnavailableException;
import com.sentinelpay.payment.dto.PaymentRequest;
import com.sentinelpay.payment.dto.RefundRequest;
import com.sentinelpay.payment.entity.IdempotencyKey;
import com.sentinelpay.payment.entity.Payment;
import com.sentinelpay.payment.enums.IdempotencyStatus;
import com.sentinelpay.payment.enums.PaymentStatus;
import com.sentinelpay.payment.exception.IdempotencyConflictException;
import com.sentinelpay.payment.exception.IdempotencyRequestInProgressException;
import com.sentinelpay.payment.exception.PaymentGatewayUnavailableException;
import com.sentinelpay.payment.exception.RefundAmountExceededException;
import com.sentinelpay.payment.exception.UnauthorizedPaymentAccessException;
import com.sentinelpay.payment.repository.IdempotencyKeyRepository;
import com.sentinelpay.payment.repository.PaymentRepository;
import com.sentinelpay.payment.repository.RefundRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit tests of the idempotency decision logic and payment orchestration. The bank is a Mockito
 * mock; repositories are mocks backed by small in-memory maps.
 */
@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final UUID USER = UUID.randomUUID();
    private static final UUID OTHER_USER = UUID.randomUUID();
    private static final UUID KEY = UUID.randomUUID();
    private static final Instant NOW = Instant.parse("2026-12-17T10:00:00Z");

    @Mock PaymentRepository paymentRepository;
    @Mock IdempotencyKeyRepository keyRepository;
    @Mock RefundRepository refundRepository;
    @Mock OutboxEventWriter outbox;
    @Mock BankClient bank;
    @Mock PlatformTransactionManager txManager;

    private final Map<UUID, Payment> payments = new HashMap<>();
    private PaymentService service;

    @BeforeEach
    void setUp() {
        service = new PaymentService(paymentRepository, keyRepository, refundRepository, outbox, bank,
                txManager, Duration.ofHours(24), Clock.fixed(NOW, ZoneOffset.UTC));

        lenient().when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            if (p.getPaymentId() == null) {
                ReflectionTestUtils.setField(p, "paymentId", UUID.randomUUID());
            }
            payments.put(p.getPaymentId(), p);
            return p;
        });
        lenient().when(paymentRepository.findById(any(UUID.class)))
                .thenAnswer(inv -> Optional.ofNullable(payments.get(inv.<UUID>getArgument(0))));
    }

    private static PaymentRequest request(String amount) {
        return new PaymentRequest("ORD-1", new BigDecimal(amount), "USD",
                new PaymentRequest.PaymentMethod("CARD", "tok_4f9a1c2e7b", "4242", "VISA"), "checkout");
    }

    private Payment storedPayment(UUID owner, PaymentStatus... path) {
        Payment p = new Payment(owner, new BigDecimal("100.00"), "USD", PaymentStatus.CREATED,
                "tok", "**** **** **** 4242", "c", "ORD-1", null, "VISA");
        for (PaymentStatus s : path) {
            switch (s) {
                case AUTHORIZED -> p.authorize();
                case CAPTURED -> p.capture();
                case DECLINED -> p.decline("Insufficient funds");
                case FAILED -> p.fail("Payment gateway unavailable");
                default -> throw new IllegalArgumentException(s.name());
            }
        }
        return paymentRepository.save(p);
    }

    private IdempotencyKey storedKey(Payment payment, PaymentRequest request, IdempotencyStatus status) {
        IdempotencyKey key = new IdempotencyKey(KEY, payment.getPaymentId(),
                RequestFingerprint.of(USER, request), Duration.ofHours(24), NOW);
        if (status == IdempotencyStatus.COMPLETED) {
            key.markCompleted();
        }
        return key;
    }

    // --------------------------------------------------------------- first request

    @Test
    void approvedCharge_capturesPaymentWritesOutboxAndCompletesKey() {
        when(keyRepository.findById(KEY)).thenReturn(Optional.empty());
        when(bank.charge(any())).thenReturn(BankChargeResult.approved("AUTH-1"));

        PaymentResult result = service.createPayment(USER, KEY, request("249.99"), "corr-1");

        assertThat(result.created()).isTrue();
        assertThat(result.payment().status()).isEqualTo(PaymentStatus.CAPTURED);
        assertThat(result.payment().maskedCard()).isEqualTo("**** **** **** 4242");
        verify(outbox).write(eq(PaymentEvent.PAYMENT_CAPTURED), any(Payment.class),
                eq(new BigDecimal("249.99")), eq("corr-1"));

        ArgumentCaptor<BankChargeRequest> sent = ArgumentCaptor.forClass(BankChargeRequest.class);
        verify(bank).charge(sent.capture());
        assertThat(sent.getValue().paymentId()).isEqualTo(result.payment().paymentId());
    }

    @Test
    void decline_isRecordedOnceAndNeverRetried() {
        when(keyRepository.findById(KEY)).thenReturn(Optional.empty());
        when(bank.charge(any())).thenReturn(BankChargeResult.declined("Insufficient funds"));

        PaymentResult result = service.createPayment(USER, KEY, request("10.00"), "corr-1");

        assertThat(result.payment().status()).isEqualTo(PaymentStatus.DECLINED);
        assertThat(result.payment().failureReason()).isEqualTo("Insufficient funds");
        verify(bank).charge(any());   // exactly once
        verify(outbox).write(eq(PaymentEvent.PAYMENT_DECLINED), any(), any(), anyString());
    }

    @Test
    void bankUnavailable_marksPaymentFailedAndAnswers503() {
        when(keyRepository.findById(KEY)).thenReturn(Optional.empty());
        when(bank.charge(any())).thenThrow(new BankUnavailableException("connection refused"));

        assertThatThrownBy(() -> service.createPayment(USER, KEY, request("10.00"), "corr-1"))
                .isInstanceOf(PaymentGatewayUnavailableException.class);

        assertThat(payments.values()).singleElement()
                .satisfies(p -> assertThat(p.getStatus()).isEqualTo(PaymentStatus.FAILED));
        verify(outbox).write(eq(PaymentEvent.PAYMENT_FAILED), any(), any(), anyString());
    }

    // --------------------------------------------------------------- retries with the same key

    @Test
    void sameKeySamePayload_returnsOriginalPaymentWithoutCharging() {
        PaymentRequest req = request("249.99");
        Payment original = storedPayment(USER, PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED);
        when(keyRepository.findById(KEY)).thenReturn(Optional.of(storedKey(original, req, IdempotencyStatus.COMPLETED)));

        PaymentResult result = service.createPayment(USER, KEY, req, "corr-2");

        assertThat(result.created()).isFalse();
        assertThat(result.payment().paymentId()).isEqualTo(original.getPaymentId());
        verifyNoInteractions(bank);
        assertThat(payments).hasSize(1);   // no second payment row
    }

    @Test
    void sameKeyEquivalentAmountFormatting_isStillTheSameRequest() {
        Payment original = storedPayment(USER, PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED);
        when(keyRepository.findById(KEY))
                .thenReturn(Optional.of(storedKey(original, request("10.0"), IdempotencyStatus.COMPLETED)));

        PaymentResult result = service.createPayment(USER, KEY, request("10.00"), "corr-2");

        assertThat(result.payment().paymentId()).isEqualTo(original.getPaymentId());
        verifyNoInteractions(bank);
    }

    @Test
    void sameKeyDifferentPayload_isConflict() {
        Payment original = storedPayment(USER, PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED);
        when(keyRepository.findById(KEY))
                .thenReturn(Optional.of(storedKey(original, request("249.99"), IdempotencyStatus.COMPLETED)));

        assertThatThrownBy(() -> service.createPayment(USER, KEY, request("1.00"), "corr-2"))
                .isInstanceOf(IdempotencyConflictException.class);
        verifyNoInteractions(bank);
    }

    @Test
    void sameKeyFromAnotherUser_isConflict_neverAnotherUsersPayment() {
        PaymentRequest req = request("249.99");
        Payment original = storedPayment(USER, PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED);
        when(keyRepository.findById(KEY)).thenReturn(Optional.of(storedKey(original, req, IdempotencyStatus.COMPLETED)));

        assertThatThrownBy(() -> service.createPayment(OTHER_USER, KEY, req, "corr-2"))
                .isInstanceOf(IdempotencyConflictException.class);
    }

    @Test
    void sameKeyWhileFirstRequestStillRunning_isInProgress() {
        PaymentRequest req = request("249.99");
        Payment inFlight = storedPayment(USER);
        when(keyRepository.findById(KEY)).thenReturn(Optional.of(storedKey(inFlight, req, IdempotencyStatus.PENDING)));

        assertThatThrownBy(() -> service.createPayment(USER, KEY, req, "corr-2"))
                .isInstanceOf(IdempotencyRequestInProgressException.class);
        verifyNoInteractions(bank);
    }

    @Test
    void replayOfFailedPayment_returnsTheSame503() {
        PaymentRequest req = request("249.99");
        Payment failed = storedPayment(USER, PaymentStatus.FAILED);
        when(keyRepository.findById(KEY)).thenReturn(Optional.of(storedKey(failed, req, IdempotencyStatus.COMPLETED)));

        assertThatThrownBy(() -> service.createPayment(USER, KEY, req, "corr-2"))
                .isInstanceOf(PaymentGatewayUnavailableException.class)
                .hasMessageContaining(failed.getPaymentId().toString());
        verifyNoInteractions(bank);
    }

    @Test
    void losingTheInsertRace_replaysTheWinnerAndNeverCallsTheBank() {
        PaymentRequest req = request("249.99");
        Payment winner = storedPayment(USER, PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED);
        when(keyRepository.findById(KEY))
                .thenReturn(Optional.empty())                                  // not there when we looked
                .thenReturn(Optional.of(storedKey(winner, req, IdempotencyStatus.COMPLETED)));
        when(keyRepository.saveAndFlush(any())).thenThrow(new DataIntegrityViolationException("duplicate key"));

        PaymentResult result = service.createPayment(USER, KEY, req, "corr-2");

        assertThat(result.payment().paymentId()).isEqualTo(winner.getPaymentId());
        assertThat(result.created()).isFalse();
        verifyNoInteractions(bank);
    }

    @Test
    void expiredKey_isForgottenAndTheRequestIsProcessedAsNew() {
        PaymentRequest req = request("249.99");
        Payment old = storedPayment(USER, PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED);
        IdempotencyKey expired = new IdempotencyKey(KEY, old.getPaymentId(),
                RequestFingerprint.of(USER, req), Duration.ofHours(1), NOW.minus(Duration.ofHours(2)));
        when(keyRepository.findById(KEY)).thenReturn(Optional.of(expired)).thenReturn(Optional.empty());
        when(bank.charge(any())).thenReturn(BankChargeResult.approved("AUTH-2"));

        PaymentResult result = service.createPayment(USER, KEY, req, "corr-3");

        verify(keyRepository).deleteIfExpired(eq(KEY), any());
        assertThat(result.created()).isTrue();
        assertThat(result.payment().paymentId()).isNotEqualTo(old.getPaymentId());
    }

    // --------------------------------------------------------------- read & refund

    @Test
    void userCannotReadAnotherUsersPayment_adminCan() {
        Payment p = storedPayment(USER, PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED);

        assertThatThrownBy(() -> service.getPayment(p.getPaymentId(), OTHER_USER, false))
                .isInstanceOf(UnauthorizedPaymentAccessException.class);
        assertThat(service.getPayment(p.getPaymentId(), OTHER_USER, true).paymentId()).isEqualTo(p.getPaymentId());
        assertThat(service.getPayment(p.getPaymentId(), USER, false).paymentId()).isEqualTo(p.getPaymentId());
    }

    @Test
    void partialRefund_writesRefundEventWithTheRefundedAmount() {
        Payment p = storedPayment(USER, PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED);
        when(refundRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var response = service.refund(p.getPaymentId(), OTHER_USER,
                new RefundRequest(new BigDecimal("40.00"), "customer request"), "corr-4");

        assertThat(response.paymentStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(response.totalRefunded()).isEqualByComparingTo("40.00");
        verify(outbox).write(eq(PaymentEvent.PAYMENT_REFUNDED), eq(p), eq(new BigDecimal("40.00")), eq("corr-4"));
    }

    @Test
    void refundAboveCapturedAmount_isRejectedAndNothingIsWritten() {
        Payment p = storedPayment(USER, PaymentStatus.AUTHORIZED, PaymentStatus.CAPTURED);

        assertThatThrownBy(() -> service.refund(p.getPaymentId(), OTHER_USER,
                new RefundRequest(new BigDecimal("100.01"), "too much"), "corr-5"))
                .isInstanceOf(RefundAmountExceededException.class);
        verifyNoInteractions(refundRepository, outbox);
    }
}
