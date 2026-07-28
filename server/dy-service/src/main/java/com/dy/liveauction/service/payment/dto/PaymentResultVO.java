package com.dy.liveauction.service.payment.dto;

import lombok.Builder;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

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
