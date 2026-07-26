package com.dy.liveauction.service.fund;

import com.dy.liveauction.common.exception.BizException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DepositCalculatorTest {

    // The expected values are hand-calculated currency amounts.
    private final DepositCalculator calculator = new DepositCalculator();

    @Test
    void calculatesTenPercentUsingCurrencyRounding() {
        assertThat(calculator.calculate(new BigDecimal("800.00"), new BigDecimal("0.1000")))
                .isEqualByComparingTo("80.00");
        assertThat(calculator.calculate(new BigDecimal("10.05"), new BigDecimal("0.1000")))
                .isEqualByComparingTo("1.01");
    }

    @Test
    void usesTheDefaultRateWhenNoRateIsProvided() {
        assertThat(calculator.calculate(new BigDecimal("200.00"), null))
                .isEqualByComparingTo("20.00");
    }

    @Test
    void rejectsStartPriceBelowTenCents() {
        assertThatThrownBy(() -> calculator.calculate(new BigDecimal("0.09"), new BigDecimal("0.1000")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("起拍价");
    }
}
