package com.dy.liveauction.service.auction.redis;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Redis拍卖快照 —— 记录拍卖在Redis中的瞬时状态
 *
 * 用途：
 *   在Redis和数据库之间传递拍卖的最终状态
 *   用于结算、取消等操作后持久化到数据库
 *
 * 字段说明：
 *   - currentPrice：当前最高出价
 *   - currentBidderId：当前最高出价者ID
 * *  - bidCount：总出价次数
 *   - actualEndTime：实际结束时间（延时后）
 *   - status：拍卖状态（ENDED/SOLD/CANCELLED）
 *   - version：乐观锁版本号
 *
 * 使用场景：
 *   - 拍卖到期结算时，从Redis读取最终状态持久化到DB
 *   - 拍卖取消时，保存取消前的快照
 *   - 用于乐观锁校验，防止并发覆盖
 */
public record RedisAuctionSnapshot(
        BigDecimal currentPrice,
        Long currentBidderId,
        Integer bidCount,
        LocalDateTime actualEndTime,
        Integer status,
        Long version) {
}
