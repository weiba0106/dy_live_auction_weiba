package com.dy.liveauction.dao.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付流水实体 — 对应 payment_records 表，与订单分离记录每次支付尝试
 *
 * 幂等与临界态设计：
 *   - payNo 唯一业务号；uk_payment_records_order_pay(order_id, pay_no)
 *     保证同一订单重复点击支付复用同一未完成支付单
 *   - status 见 PaymentStatus 枚举；渠道回调/主动查询结果写入 rawNotify
 *   - simulatedResult 仅供模拟支付网关使用，生产关闭该开关后不生效
 */
@Data
@TableName("payment_records")
public class PaymentRecord {
    @TableId(type = IdType.AUTO)
    private Long id;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
    private String payNo;
    private Long orderId;
    private Long userId;
    private BigDecimal amount;
    private String channel;
    private String channelTradeNo;
    private Integer status;
    private String simulatedResult;
    private LocalDateTime requestedAt;
    private LocalDateTime paidAt;
    private LocalDateTime closedAt;
    private String rawNotify;
}
