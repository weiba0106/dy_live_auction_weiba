package com.dy.liveauction.dao.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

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
