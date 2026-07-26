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
@TableName("auction_registrations")
public class AuctionRegistration {
    @TableId(type = IdType.AUTO)
    private Long id;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
    private String registrationNo;
    private Long itemId;
    private Long userId;
    private BigDecimal depositRate;
    private BigDecimal depositAmount;
    private Integer status;
    private LocalDateTime registeredAt;
    private LocalDateTime releasedAt;
    private LocalDateTime offsetAt;
    private LocalDateTime forfeitedAt;
}
