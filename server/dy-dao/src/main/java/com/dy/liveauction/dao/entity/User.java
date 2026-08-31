package com.dy.liveauction.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 用户实体 — 对应 users 表
 *
 * 资金字段：
 *   - balance 可用余额；frozenBalance 冻结金额（报名保证金占用）
 *   - 冻结/释放/抵扣/没收均通过 fund_flows 幂等流水操作，
 *     保证 balance + frozenBalance 与流水可对账
 * role 见 UserRole 枚举；passwordHash 存密码摘要，不存明文
 */
@Data
@TableName("users")
public class User {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    private String username;
    private String passwordHash;
    private String nickname;
    private String avatar;
    private Integer role;
    private BigDecimal balance;
    private BigDecimal frozenBalance;
}
