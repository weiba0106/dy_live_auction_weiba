package com.dy.liveauction.service.fund;

import com.dy.liveauction.common.exception.BizException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 保证金计算器 — 保证金 = 起拍价 × 保证金率（固定 10%）
 */
@Component
public class DepositCalculator {
    /** 固定保证金率 10% */
    public static final BigDecimal DEFAULT_RATE = new BigDecimal("0.1000");
    /** 起拍价下限（与规则校验器一致） */
    private static final BigDecimal MIN_START_PRICE = new BigDecimal("0.10");

    /**
     * 计算保证金金额（四舍五入保留两位）
     *
     * @param startPrice  起拍价，低于 0.10 拒绝
     * @param depositRate 保证金率，必须为 0.1000（当前版本固定比例）
     * @return 保证金金额
     */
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
