package com.dy.liveauction.service.auction;

import com.dy.liveauction.common.exception.BizException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 拍卖规则校验器
 *
 * 校验拍卖的定价规则，确保：
 *   - 起拍价不低于最小值（0.10元）
 *   - 加价幅度必须为正数
 *   - 封顶价必须高于首次合法出价（起拍价+加价幅度）
 *
 * 在创建/修改拍卖时调用
 */
@Component
public class AuctionRuleValidator {

    private static final BigDecimal MIN_START_PRICE = new BigDecimal("0.10");

    /**
     * 校验拍卖定价规则
     *
     * @param startPrice      起拍价
     * @param incrementAmount 加价幅度
     * @param maxPrice        封顶价（可选）
     * @throws BizException 校验失败时抛出
     */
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
