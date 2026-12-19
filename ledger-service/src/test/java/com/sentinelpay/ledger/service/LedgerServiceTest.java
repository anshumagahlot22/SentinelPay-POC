package com.sentinelpay.ledger.service;

import com.sentinelpay.common.event.PaymentEvent;
import com.sentinelpay.ledger.repository.LedgerEntryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LedgerServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-18T10:00:00Z");

    private LedgerEntryRepository repository;
    private LedgerService service;

    @BeforeEach
    void setUp() {
        repository = mock(LedgerEntryRepository.class);
        service = new LedgerService(repository, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static PaymentEvent event(String type, String amount) {
        return new PaymentEvent(UUID.randomUUID(), type, UUID.randomUUID(), "order-7",
                UUID.randomUUID().toString(), new BigDecimal(amount), "usd", "CAPTURED",
                "corr-1", NOW.minusSeconds(5));
    }

    private void insertReturns(int rows) {
        when(repository.insertIfAbsent(any(), any(), any(), any(), any(), anyString(), any(), anyString(),
                any(), any(), any())).thenReturn(rows);
    }

    @Test
    void capturedEventBecomesAPositiveCharge() {
        insertReturns(1);
        PaymentEvent captured = event(PaymentEvent.PAYMENT_CAPTURED, "120.50");

        assertThat(service.record(captured)).isEqualTo(RecordOutcome.RECORDED);

        ArgumentCaptor<BigDecimal> amount = ArgumentCaptor.forClass(BigDecimal.class);
        verify(repository).insertIfAbsent(any(), eq(captured.eventId()), eq(captured.paymentId()), any(), any(),
                eq("CHARGE"), amount.capture(), eq("USD"), eq("corr-1"), eq(captured.occurredAt()), eq(NOW));
        assertThat(amount.getValue()).isEqualByComparingTo("120.50");
    }

    @Test
    void refundedEventBecomesANegativeRefund() {
        insertReturns(1);

        service.record(event(PaymentEvent.PAYMENT_REFUNDED, "40.00"));

        ArgumentCaptor<BigDecimal> amount = ArgumentCaptor.forClass(BigDecimal.class);
        verify(repository).insertIfAbsent(any(), any(), any(), any(), any(), eq("REFUND"), amount.capture(),
                any(), any(), any(), any());
        assertThat(amount.getValue()).isEqualByComparingTo("-40.00");
    }

    @Test
    void alreadyRecordedEventIsReportedAsDuplicate() {
        insertReturns(0);

        assertThat(service.record(event(PaymentEvent.PAYMENT_CAPTURED, "10"))).isEqualTo(RecordOutcome.DUPLICATE);
    }

    @Test
    void declinedAndFailedEventsWriteNothing() {
        assertThat(service.record(event(PaymentEvent.PAYMENT_DECLINED, "10"))).isEqualTo(RecordOutcome.IGNORED);
        assertThat(service.record(event(PaymentEvent.PAYMENT_FAILED, "10"))).isEqualTo(RecordOutcome.IGNORED);

        verify(repository, never()).insertIfAbsent(any(), any(), any(), any(), any(), any(), any(), any(),
                any(), any(), any());
    }

    @Test
    void nonPositiveAmountIsAPoisonMessage() {
        assertThatThrownBy(() -> service.record(event(PaymentEvent.PAYMENT_CAPTURED, "0")))
                .isInstanceOf(InvalidPaymentEventException.class);
    }

    @Test
    void missingCurrencyIsAPoisonMessage() {
        PaymentEvent noCurrency = new PaymentEvent(UUID.randomUUID(), PaymentEvent.PAYMENT_CAPTURED,
                UUID.randomUUID(), "o", "u", BigDecimal.TEN, null, "CAPTURED", null, NOW);

        assertThatThrownBy(() -> service.record(noCurrency)).isInstanceOf(InvalidPaymentEventException.class);
    }
}
