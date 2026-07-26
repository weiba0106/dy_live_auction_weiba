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
        BigDecimal deposit = calculator.calculate(new BigDecimal("800.00"), new BigDecimal("0.1000"));
        assertThat(deposit)
                .isEqualByComparingTo("80.00");
        assertThat(deposit.scale()).isEqualTo(2);
        assertThat(calculator.calculate(new BigDecimal("10.05"), new BigDecimal("0.1000")))
                .isEqualByComparingTo("1.01");
    }

    @Test
    void usesTheDefaultRateWhenNoRateIsProvided() {
        assertThat(calculator.calculate(new BigDecimal("200.00"), null))
                .isEqualByComparingTo("20.00");
    }

    @Test
    void rejectsAnyRateOtherThanTheFixedTenPercentRate() {
        assertThatThrownBy(() -> calculator.calculate(new BigDecimal("100.00"), new BigDecimal("0.2000")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("保证金比例");
    }

    @Test
    void rejectsStartPriceBelowTenCents() {
        assertThatThrownBy(() -> calculator.calculate(new BigDecimal("0.09"), new BigDecimal("0.1000")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("起拍价");
    }
}
