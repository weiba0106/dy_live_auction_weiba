package com.dy.liveauction.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 拍品实体 — 对应 auction_items 表，竞拍系统的核心表
 *
 * 字段设计要点：
 *   - 规则配置（创建后不可改）：startPrice 起拍价、incrementAmount 加价幅度、
 *     maxPrice 封顶价（null 表示无封顶）、durationMinutes 时长、delaySeconds 防狙击延时
 *   - 实时状态（出价时更新）：currentPrice 当前价、currentBidderId 当前最高出价人、
 *     bidCount 出价次数、actualEndTime 实际结束时间（会被延时出价向后推）
 *   - status 见 AuctionStatus 枚举；成交后写 winnerId
 *   - redisVersion：MySQL 侧维护的版本号，与 Redis 裁决层 version 对齐，
 *     用于回写时防止旧事件覆盖新状态（只有更高版本才更新）
 */
@Data
@TableName("auction_items")
public class AuctionItem {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    private Long roomId;
    private Long merchantId;
    private String name;
    private String description;
    private String images;
    private BigDecimal startPrice;
    private BigDecimal depositRate;
    private BigDecimal incrementAmount;
    private BigDecimal maxPrice;
    private Integer durationMinutes;
    private Integer delaySeconds;
    private BigDecimal currentPrice;
    private Long currentBidderId;
    private Integer bidCount;
    private LocalDateTime startTime;
    private LocalDateTime plannedEndTime;
    private LocalDateTime actualEndTime;
    private Integer status;
    private Long winnerId;
    private String cancelReason;
    private Long redisVersion;
}
