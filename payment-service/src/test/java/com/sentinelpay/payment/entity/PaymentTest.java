package com.sentinelpay.payment.entity;

import com.sentinelpay.payment.dto.PaymentResponse;
import com.sentinelpay.payment.enums.PaymentStatus;
import com.sentinelpay.payment.exception.InvalidStateTransitionException;
import com.sentinelpay.payment.exception.RefundAmountExceededException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentTest {

    private static Payment newPayment() {
        return new Payment(UUID.randomUUID(), new BigDecimal("249.99"), "USD", PaymentStatus.CREATED,
                "tok_4f9a1c2e7b", "**** **** **** 4242", "corr-1",
                "ORD-2026-000123", "checkout", "VISA");
    }

    @Test
    void happyPath_createdToAuthorizedToCapturedToRefunded() {
        Payment payment = newPayment();

        payment.authorize();
        payment.capture();
        payment.refund(new BigDecimal("249.99"));

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getFailureReason()).isNull();
    }

    @Test
    void decline_fromCreated_setsStatusAndReason() {
        Payment payment = newPayment();

        payment.decline("Insufficient funds");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.DECLINED);
        assertThat(payment.getFailureReason()).isEqualTo("Insufficient funds");
    }

    @Test
    void decline_afterAuthorized_throws() {
        Payment payment = newPayment();
        payment.authorize();

        assertThatThrownBy(() -> payment.decline("too late"))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("AUTHORIZED to DECLINED");
        assertThat(payment.getFailureReason()).isNull();
    }

    @Test
    void fail_fromCreated_setsStatusAndReason() {
        Payment payment = newPayment();

        payment.fail("Bank timeout");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(payment.getFailureReason()).isEqualTo("Bank timeout");
    }

    @Test
    void fail_fromAuthorized_setsStatusAndReason() {
        Payment payment = newPayment();
        payment.authorize();

        payment.fail("Capture timed out");

        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.FAILED);
        assertThat(payment.getFailureReason()).isEqualTo("Capture timed out");
    }

    @Test
    void decline_fromDeclined_throws_declineIsFinal() {
        Payment payment = newPayment();
        payment.decline("Insufficient funds");

        assertThatThrownBy(payment::authorize)
                .isInstanceOf(InvalidStateTransitionException.class);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.DECLINED);
    }

    @Test
    void decline_fromRefunded_throwsAndKeepsState() {
        Payment payment = newPayment();
        payment.authorize();
        payment.capture();
        payment.refund(new BigDecimal("249.99"));

        assertThatThrownBy(() -> payment.decline("late decline"))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("REFUNDED to DECLINED");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getFailureReason()).isNull();
    }

    @Test
    void fail_fromCaptured_throws() {
        Payment payment = newPayment();
        payment.authorize();
        payment.capture();

        assertThatThrownBy(() -> payment.fail("oops"))
                .isInstanceOf(InvalidStateTransitionException.class);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTURED);
    }

    @Test
    void refund_beforeCapture_throws() {
        Payment payment = newPayment();

        assertThatThrownBy(() -> payment.refund(BigDecimal.ONE))
                .isInstanceOf(InvalidStateTransitionException.class)
                .hasMessageContaining("CREATED to REFUNDED");
    }

    @Test
    void paymentResponse_exposesOnlyMaskedCard() {
        Payment payment = newPayment();

        PaymentResponse response = PaymentResponse.from(payment);

        assertThat(response.maskedCard()).isEqualTo("**** **** **** 4242");
        assertThat(response.merchantOrderId()).isEqualTo("ORD-2026-000123");
        assertThat(response.status()).isEqualTo(PaymentStatus.CREATED);
        assertThat(response.toString()).doesNotContain("tok_4f9a1c2e7b");
    }

    @Test
    void partialRefunds_accumulateUntilFullyRefunded() {
        Payment payment = newPayment();
        payment.authorize();
        payment.capture();

        payment.refund(new BigDecimal("100.00"));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(payment.getRefundableAmount()).isEqualByComparingTo("149.99");

        payment.refund(new BigDecimal("149.99"));
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getRefundedAmount()).isEqualByComparingTo("249.99");
    }

    @Test
    void refund_moreThanRemaining_throwsAndKeepsState() {
        Payment payment = newPayment();
        payment.authorize();
        payment.capture();
        payment.refund(new BigDecimal("200.00"));

        assertThatThrownBy(() -> payment.refund(new BigDecimal("50.00")))
                .isInstanceOf(RefundAmountExceededException.class)
                .hasMessageContaining("49.99");
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);
        assertThat(payment.getRefundedAmount()).isEqualByComparingTo("200.00");
    }

    @Test
    void refund_ofZeroOrNegative_isRejected() {
        Payment payment = newPayment();
        payment.authorize();
        payment.capture();

        assertThatThrownBy(() -> payment.refund(BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> payment.refund(new BigDecimal("-1"))).isInstanceOf(IllegalArgumentException.class);
    }
}
