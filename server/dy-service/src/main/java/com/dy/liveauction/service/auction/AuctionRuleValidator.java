package com.dy.liveauction.service.auction;

import com.dy.liveauction.common.exception.BizException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * 竞拍规则校验器 — 拍品创建/修改时的规则合法性检查
 *
 * 三条规则：
 *   1. 起拍价不低于 0.10 元（防止 0 元起拍引发的异常价格）
 *   2. 加价幅度必须大于 0（保证价格线性递增不变量）
 *   3. 封顶价若设置，不得低于“起拍价 + 一次加价”（保证至少能出一手合法价）
 */
@Component
public class AuctionRuleValidator {

    /** 起拍价下限 */
    private static final BigDecimal MIN_START_PRICE = new BigDecimal("0.10");

    /**
     * 校验拍品价格规则，任一规则不满足则抛业务异常
     *
     * @param startPrice      起拍价
     * @param incrementAmount 加价幅度
     * @param maxPrice        封顶价，null 表示无封顶
     * @throws BizException 规则不合法时抛出（附具体原因）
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
