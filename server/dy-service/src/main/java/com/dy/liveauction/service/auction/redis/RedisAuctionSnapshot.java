package com.dy.liveauction.service.auction.redis;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Redis 拍品实时状态快照 — 读路径用 Redis 覆盖 MySQL 静态字段的载体
 *
 * @param currentPrice    当前最高价（元）
 * @param currentBidderId 当前最高出价人（无出价为 null）
 * @param bidCount        出价次数
 * @param actualEndTime   实际结束时间（含延时顺延）
 * @param status          实时状态码
 * @param version         裁决版本号（递增，用于乱序保护）
 */
public record RedisAuctionSnapshot(
        BigDecimal currentPrice,
        Long currentBidderId,
        Integer bidCount,
        LocalDateTime actualEndTime,
        Integer status,
        Long version) {
}
