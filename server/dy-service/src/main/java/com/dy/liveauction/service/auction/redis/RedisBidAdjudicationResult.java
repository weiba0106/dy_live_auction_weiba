package com.dy.liveauction.service.auction.redis;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Redis Lua 出价裁决结果 — 内部传输对象（对外转 BidResultVO）
 *
 * 除出价本身信息外，额外携带 roomId/itemName（WS 广播用）
 * 与 oldPrice/oldBidderId（被超越提醒用）；
 * duplicate=true 表示命中幂等去重，返回的是首次出价的结果
 */
@Data
public class RedisBidAdjudicationResult {
    private Long itemId;
    private Long roomId;
    private String itemName;
    private Long userId;
    private BigDecimal amount;
    private BigDecimal oldPrice;
    private Long oldBidderId;
    private Integer bidCount;
    private LocalDateTime actualEndTime;
    private boolean delayed;
    private boolean sold;
    private Long version;
    private boolean duplicate;
}
