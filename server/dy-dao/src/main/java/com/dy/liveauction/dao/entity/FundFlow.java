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
 * 资金流水实体 — 对应 fund_flows 表
 *
 * 幂等核心：
 *   - bizNo + type 组成唯一键 uk_fund_flows_biz_type，
 *     任何资金动作（冻结/释放/抵扣/没收/退款）用固定业务号，
 *     重复任务/重复回调命中唯一键直接返回，不会重复动账
 *   - bizNo 命名规则示例：DEPOSIT_FREEZE:{registrationNo}、DEPOSIT_FORFEIT:{orderId}
 *   - type/status 见 FundFlowType / FundFlowStatus 枚举
 */
@Data
@TableName("fund_flows")
public class FundFlow {
    @TableId(type = IdType.AUTO)
    private Long id;
    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;
    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;
    private String flowNo;
    private String bizNo;
    private Long registrationId;
    private Long orderId;
    private Long itemId;
    private Long userId;
    private BigDecimal amount;
    private Integer type;
    private Integer status;
}
