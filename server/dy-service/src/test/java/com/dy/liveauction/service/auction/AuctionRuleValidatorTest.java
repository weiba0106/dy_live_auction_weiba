package com.dy.liveauction.service.auction;

import com.dy.liveauction.common.exception.BizException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuctionRuleValidatorTest {

    // These inputs exercise the public validation contract directly.
    private final AuctionRuleValidator validator = new AuctionRuleValidator();

    @Test
    void rejectsStartPriceBelowTenCents() {
        assertThatThrownBy(() -> validator.validate(money("0.09"), money("1"), null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("起拍价");
    }

    @Test
    void rejectsNonPositiveIncrement() {
        assertThatThrownBy(() -> validator.validate(money("100"), money("0"), null))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("加价幅度");
    }

    @Test
    void rejectsCapBelowFirstLegalBid() {
        assertThatThrownBy(() -> validator.validate(money("100"), money("10"), money("109")))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("封顶价");
    }

    @Test
    void acceptsCapEqualToFirstLegalBid() {
        validator.validate(money("100"), money("10"), money("110"));
    }

    private BigDecimal money(String value) {
        return new BigDecimal(value);
    }
}
