package com.dy.liveauction.service.auction;

import com.dy.liveauction.common.exception.BizException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

@Component
public class AuctionRuleValidator {
    private static final BigDecimal MIN_START_PRICE = new BigDecimal("0.10");

    public void validate(BigDecimal startPrice, BigDecimal incrementAmount, BigDecimal maxPrice) {
        if (startPrice == null || startPrice.compareTo(MIN_START_PRICE) < 0) {
            throw new BizException(400, "起拍价不得低于 0.10 元");
        }
        if (incrementAmount == null || incrementAmount.signum() <= 0) {
            throw new BizException(400, "加价幅度必须大于 0");
        }
        if (maxPrice != null && maxPrice.compareTo(startPrice.add(incrementAmount)) < 0) {
            throw new BizException(400, "封顶价不得低于首次合法出价");
        }
    }
}
