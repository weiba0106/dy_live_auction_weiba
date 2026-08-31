package com.dy.liveauction.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 订单实体 — 对应 orders 表，成交后由事件监听器自动创建
 *
 * 字段设计要点：
 *   - 金额三件套：finalPrice 成交价、depositAmount 保证金（抵扣）、
 *     payableAmount = finalPrice - depositAmount 实际应付尾款
 *   - 支付临界态：payDeadline 支付截止、protectUntil 保护期截止，
 *     保护期内支付回调与超时关单通过 CAS 竞争，避免误关误罚
 *   - status 见 OrderStatus 枚举；version 用于并发更新控制
 *   - 同一拍品最多一张订单（由成交事件幂等保证）
 */
@Data
@TableName("orders")
public class Order {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    private Long itemId;
    private Long buyerId;
    private Long sellerId;
    private BigDecimal finalPrice;
    private BigDecimal depositAmount;
    private BigDecimal payableAmount;
    private Integer status;
    private LocalDateTime payDeadline;
    private LocalDateTime protectUntil;
    private LocalDateTime paidAt;
    private LocalDateTime closedAt;
    private Long version;
}
