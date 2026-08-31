package com.dy.liveauction.service.auction.dto;

import com.dy.liveauction.service.auction.redis.RedisBidAdjudicationResult;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 出价结果 VO — Redis Lua 裁决结果的对外展示结构
 *
 * 关键字段：
 *   - delayed：本次出价是否触发了延时（结束时间被顺延）
 *   - sold：是否触发封顶价直接成交
 *   - version：Redis 裁决版本号，客户端用于乱序消息丢弃
 *   - duplicate：true 表示 requestId 重复请求，返回的是幂等结果而非新出价
 */
@Data
public class BidResultVO {
    private Long itemId;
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

    /**
     * 从 Redis 裁决结果构造对外 VO
     *
     * @param result Redis Lua 裁决结果
     * @return 出价结果 VO
     */
    public static BidResultVO from(RedisBidAdjudicationResult result) {
        BidResultVO vo = new BidResultVO();
        vo.setItemId(result.getItemId());
        vo.setUserId(result.getUserId());
        vo.setAmount(result.getAmount());
        vo.setOldPrice(result.getOldPrice());
        vo.setOldBidderId(result.getOldBidderId());
        vo.setBidCount(result.getBidCount());
        vo.setActualEndTime(result.getActualEndTime());
        vo.setDelayed(result.isDelayed());
        vo.setSold(result.isSold());
        vo.setVersion(result.getVersion());
        vo.setDuplicate(result.isDuplicate());
        return vo;
    }
}
