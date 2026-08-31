package com.dy.liveauction.service.auction.stream;

import com.dy.liveauction.dao.entity.Bid;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * BID_ACCEPTED 出价持久化事件。
 *
 * 关键设计：
 *   - RabbitMQ wire contract 在 BidAcceptedMessage 边界严格校验
 *   - bidTime 取自 Redis Lua 裁决时传入的 occurredAtMs
 *   - 金额以分传输，解析时转回元；延迟/成交标志为 0/1 严格二值
 */
public record BidAcceptedEvent(
        String requestId,
        Long itemId,
        Long roomId,
        String itemName,
        Long userId,
        BigDecimal amount,
        BigDecimal oldPrice,
        Long oldBidderId,
        Integer bidCount,
        LocalDateTime actualEndTime,
        boolean delayed,
        boolean sold,
        Long version,
        LocalDateTime bidTime) {

    /**
     * 转 Bid 实体（isValid=0 待版本校验后由落库服务置 1）
     *
     * @return 出价实体
     */
    public Bid toBid() {
        Bid bid = new Bid();
        bid.setItemId(itemId);
        bid.setUserId(userId);
        bid.setBidAmount(amount);
        bid.setBidTime(bidTime);
        bid.setIsValid(0);
        bid.setRequestId(requestId);
        bid.setRedisVersion(version);
        return bid;
    }

}
