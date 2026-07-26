package com.dy.liveauction.service.fund;

import com.dy.liveauction.common.exception.BizException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

@Component
public class DepositCalculator {
    public static final BigDecimal DEFAULT_RATE = new BigDecimal("0.1000");
    private static final BigDecimal MIN_START_PRICE = new BigDecimal("0.10");

    public BigDecimal calculate(BigDecimal startPrice, BigDecimal depositRate) {
        if (startPrice == null || startPrice.compareTo(MIN_START_PRICE) < 0) {
            throw new BizException(400, "起拍价不得低于 0.10 元");
        }
        BigDecimal rate = depositRate == null ? DEFAULT_RATE : depositRate;
        if (rate.compareTo(DEFAULT_RATE) != 0) {
            throw new BizException(400, "保证金比例必须为 0.1000");
        }
        return startPrice.multiply(rate).setScale(2, RoundingMode.HALF_UP);
    }
}
