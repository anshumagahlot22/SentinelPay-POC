package com.sentinelpay.common.util;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CardMaskingUtilTest {

    @Test
    void maskFromLast4_validDigits_returnsFormattedMask() {
        assertThat(CardMaskingUtil.maskFromLast4("4242")).isEqualTo("**** **** **** 4242");
    }

    @Test
    void maskFromLast4_invalidInputs_throwsException() {
        assertThatThrownBy(() -> CardMaskingUtil.maskFromLast4(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CardMaskingUtil.maskFromLast4("123"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> CardMaskingUtil.maskFromLast4("12ab"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void maskPan_formatsWithSpacesOrDashes_exposesOnlyLast4() {
        assertThat(CardMaskingUtil.maskPan("4111-1111-1111-1234")).isEqualTo("**** **** **** 1234");
        assertThat(CardMaskingUtil.maskPan("4111111111114242")).isEqualTo("**** **** **** 4242");
    }

    @Test
    void maskPan_nullOrShortInput_returnsFallbackMask() {
        assertThat(CardMaskingUtil.maskPan(null)).isEqualTo("**** **** **** ****");
        assertThat(CardMaskingUtil.maskPan("12")).isEqualTo("**** **** **** ****");
    }
}
