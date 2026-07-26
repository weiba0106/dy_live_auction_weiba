package com.dy.liveauction.service.auction.dto;

import com.dy.liveauction.service.auction.redis.RedisBidAdjudicationResult;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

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
