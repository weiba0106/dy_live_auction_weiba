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
 * 报名/保证金实体 — 对应 auction_registrations 表
 *
 * 业务规则：
 *   - 同一用户对同一拍品只能报名一次：uk_auction_registrations_item_user(item_id, user_id)
 *   - 报名时冻结 startPrice * depositRate 的保证金（DepositCalculator 计算）
 *   - status 见 RegistrationStatus 枚举；各终态时间戳（releasedAt/offsetAt/forfeitedAt）
 *     仅在对应状态流转时写入，便于审计追溯
 *   - registrationNo 唯一业务号，资金流水的 biz_no 基于它生成
 */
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
