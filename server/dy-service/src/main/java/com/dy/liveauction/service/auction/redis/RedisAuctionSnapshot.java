package com.dy.liveauction.service.auction.redis;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record RedisAuctionSnapshot(
        BigDecimal currentPrice,
        Long currentBidderId,
        Integer bidCount,
        LocalDateTime actualEndTime,
        Integer status,
        Long version) {
}
