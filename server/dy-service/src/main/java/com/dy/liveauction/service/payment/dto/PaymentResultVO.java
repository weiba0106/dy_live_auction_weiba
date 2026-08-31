package com.dy.liveauction.service.payment.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付结果 VO — 订单/支付双状态与关键时间点视图
 *
 * 关键字段：payDeadline（支付截止时间）与 protectUntil（保护期结束时间），
 * 前端据此倒计时与轮询；orderStatus/paymentStatus 双轨状态供前端分步展示
 */
@Data
@Builder
public class PaymentResultVO {
    private Long orderId;
    private String payNo;
    private Integer orderStatus;
    private Integer paymentStatus;
    private BigDecimal amount;
    private LocalDateTime payDeadline;
    private LocalDateTime protectUntil;
}
