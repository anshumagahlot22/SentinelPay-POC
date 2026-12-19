package com.sentinelpay.payment.enums;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static com.sentinelpay.payment.enums.PaymentStatus.AUTHORIZED;
import static com.sentinelpay.payment.enums.PaymentStatus.CAPTURED;
import static com.sentinelpay.payment.enums.PaymentStatus.CREATED;
import static com.sentinelpay.payment.enums.PaymentStatus.DECLINED;
import static com.sentinelpay.payment.enums.PaymentStatus.FAILED;
import static com.sentinelpay.payment.enums.PaymentStatus.PARTIALLY_REFUNDED;
import static com.sentinelpay.payment.enums.PaymentStatus.REFUNDED;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Exhaustive check of the state machine: every (from, to) pair of the 7x7 matrix is asserted,
 * so adding or removing a transition by accident fails this test.
 */
class PaymentStatusTest {

    private static final Map<PaymentStatus, Set<PaymentStatus>> ALLOWED = Map.of(
            CREATED, EnumSet.of(AUTHORIZED, DECLINED, FAILED),
            AUTHORIZED, EnumSet.of(CAPTURED, FAILED),
            CAPTURED, EnumSet.of(PARTIALLY_REFUNDED, REFUNDED),
            PARTIALLY_REFUNDED, EnumSet.of(PARTIALLY_REFUNDED, REFUNDED),
            DECLINED, EnumSet.noneOf(PaymentStatus.class),
            FAILED, EnumSet.noneOf(PaymentStatus.class),
            REFUNDED, EnumSet.noneOf(PaymentStatus.class)
    );

    @Test
    void everyTransitionMatchesTheDocumentedStateMachine() {
        for (PaymentStatus from : PaymentStatus.values()) {
            for (PaymentStatus to : PaymentStatus.values()) {
                boolean expected = ALLOWED.get(from).contains(to);
                assertThat(from.canTransitionTo(to))
                        .as("%s -> %s", from, to)
                        .isEqualTo(expected);
            }
        }
    }

    @Test
    void declinedIsTerminal_neverRetried() {
        for (PaymentStatus to : PaymentStatus.values()) {
            assertThat(DECLINED.canTransitionTo(to)).as("DECLINED -> %s", to).isFalse();
        }
    }

    @Test
    void onlyCapturedMoneyIsRefundable() {
        assertThat(EnumSet.allOf(PaymentStatus.class).stream().filter(PaymentStatus::isRefundable))
                .containsExactlyInAnyOrder(CAPTURED, PARTIALLY_REFUNDED);
    }
}
