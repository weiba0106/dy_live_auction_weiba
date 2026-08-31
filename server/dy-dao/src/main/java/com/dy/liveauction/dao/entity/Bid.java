package com.dy.liveauction.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 出价记录实体 — 对应 bids 表（出价账本）
 *
 * 幂等设计：
 *   - requestId：用户端为每次出价生成的唯一请求号，网络重试复用原值，
 *     数据库唯一键 uk_bids_item_request_id(item_id, request_id) 防重复落库
 *   - redisVersion：Redis 裁决层递增版本号，随出价事件携带，
 *     用于账本回写时校验版本、防旧事件覆盖新状态
 *   - isValid：仅当前最高出价为 1，被超越后置 0
 */
@Data
@TableName("bids")
public class Bid {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    private Long itemId;
    private Long userId;
    private BigDecimal bidAmount;
    private LocalDateTime bidTime;
    private Integer isValid;
    private String clientIp;
    private String requestId;
    private Long redisVersion;
}
