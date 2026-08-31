package com.dy.liveauction.service.auction.dto;

import com.dy.liveauction.dao.entity.AuctionItem;
import lombok.Data;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

/**
 * 拍品详情 VO — 前端展示用的完整拍品视图
 *
 * 字段来源分层：
 *   - 静态规则字段：来自 MySQL（起拍价/加价幅度/封顶价/保证金率）
 *   - 实时字段：可被 Redis 快照覆盖（currentPrice/bidCount/actualEndTime/status）
 *   - 用户视角字段：registered/registrationStatus/depositAmount（登录后填充）
 *   - redisVersion：裁决版本号，前端用于丢弃乱序 WS 消息
 */
@Data
public class AuctionDetailVO {
    private Long id;
    private Long roomId;
    private String name;
    private String description;
    private String images;
    private BigDecimal startPrice;
    private BigDecimal depositRate;
    private BigDecimal depositAmount;
    private Long registrationCount;
    private Boolean registered;
    private Integer registrationStatus;
    private BigDecimal incrementAmount;
    private BigDecimal maxPrice;
    private Integer durationMinutes;
    private Integer delaySeconds;
    private BigDecimal currentPrice;
    private Long currentBidderId;
    private String currentBidderName;
    /** 成交后的最终胜者用户 ID；未成交时为空 */
    private Long winnerId;
    /** 成交后的最终胜者展示名称 */
    private String winnerName;
    private Integer bidCount;
    private LocalDateTime startTime;
    private LocalDateTime plannedEndTime;
    private LocalDateTime actualEndTime;
    private Integer status;
    private String statusDesc;
    private Long redisVersion;

    /**
     * 拍品实体转详情 VO，同时计算保证金金额（起拍价 × 保证金率，四舍五入保留两位）
     *
     * @param item 拍品实体
     * @return 详情 VO
     */
    public static AuctionDetailVO from(AuctionItem item) {
        AuctionDetailVO vo = new AuctionDetailVO();
        vo.setId(item.getId());
        vo.setRoomId(item.getRoomId());
        vo.setName(item.getName());
        vo.setDescription(item.getDescription());
        vo.setImages(item.getImages());
        vo.setStartPrice(item.getStartPrice());
        BigDecimal rate = item.getDepositRate() == null ? new BigDecimal("0.1000") : item.getDepositRate();
        vo.setDepositRate(rate);
        if (item.getStartPrice() != null) {
            vo.setDepositAmount(item.getStartPrice().multiply(rate).setScale(2, RoundingMode.HALF_UP));
        }
        vo.setRegistered(false);
        vo.setIncrementAmount(item.getIncrementAmount());
        vo.setMaxPrice(item.getMaxPrice());
        vo.setDurationMinutes(item.getDurationMinutes());
        vo.setDelaySeconds(item.getDelaySeconds());
        vo.setCurrentPrice(item.getCurrentPrice());
        vo.setCurrentBidderId(item.getCurrentBidderId());
        vo.setWinnerId(item.getWinnerId());
        vo.setBidCount(item.getBidCount());
        vo.setStartTime(item.getStartTime());
        vo.setPlannedEndTime(item.getPlannedEndTime());
        vo.setActualEndTime(item.getActualEndTime());
        vo.setStatus(item.getStatus());
        vo.setStatusDesc(statusText(item.getStatus()));
        vo.setRedisVersion(item.getRedisVersion());
        return vo;
    }

    /**
     * 状态码转中文描述（1待开始 2竞拍中 3流拍 4成交 5取消）
     *
     * @param status 状态码
     * @return 状态描述文本
     */
    private static String statusText(int status) {
        switch (status) {
            case 1: return "待开始";
            case 2: return "竞拍中";
            case 3: return "已结束(流拍)";
            case 4: return "已成交";
            case 5: return "已取消";
            default: return "未知";
        }
    }
}
