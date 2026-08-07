package com.dy.liveauction.service.fund;

import com.dy.liveauction.common.exception.BizException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * 保证金计算器
 *
 * 计算规则：
 *   保证金 = 起拍价 × 保证金比例
 *
 * 当前配置：
 *   - 默认保证金比例：0.1000（10%）
 *   - 最低起拍价：0.10 元
 *
 * 注意：当前保证金比例固定为0.1000，不允许自定义
 */
@Component
public class DepositCalculator {
    
    /** 默认保证金比例（10%） */
    public static final BigDecimal DEFAULT_RATE = new BigDecimal("0.1000");
    
    private static final BigDecimal MIN_START_PRICE = new BigDecimal("0.10");

    /**
     * 计算保证金金额
     *
     * @param startPrice   起拍价
     * @param depositRate  保证金比例（当前固定为0.1000）
     * @return 保证金金额
     * @throws BizException 起拍价低于最低值或比例不匹配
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
