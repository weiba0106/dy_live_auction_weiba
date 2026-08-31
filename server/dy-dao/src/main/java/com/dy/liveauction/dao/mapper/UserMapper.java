package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.User;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;

/**
 * 用户 Mapper — 资金动账全部在此，均为条件 UPDATE 原子完成
 *
 * 设计原则：
 *   - 所有 SQL 都带 balance >= amount / frozen_balance >= amount 护栏，
 *     余额不足时影响行数为 0，天然防止透支/重复释放
 *   - 冻结与释放成对出现；没收/结算只减 frozen（资金离开平台）
 *   - 调用方需在同一事务内配合 fund_flows 流水写入，保证可对账
 */
@Mapper
public interface UserMapper extends BaseMapper<User> {

    /**
     * 报名冻结保证金：可用余额 -> 冻结金额，余额不足返回 0
     *
     * @param userId 用户ID
     * @param amount 保证金金额
     * @return 影响行数，1=冻结成功，0=余额不足
     */
    @Update("""
            UPDATE users
            SET balance = balance - #{amount},
                frozen_balance = frozen_balance + #{amount}
            WHERE id = #{userId}
              AND balance >= #{amount}
            """)
    int freezeDeposit(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * DB-CAS 出价模式下冻结出价资金：可用余额 -> 冻结金额，
     * 出价失败（Lua/CAS 未通过）时事务回滚自动恢复
     *
     * @param userId 用户ID
     * @param amount 出价金额
     * @return 影响行数，1=冻结成功，0=余额不足
     */
    @Update("""
            UPDATE users
            SET balance = balance - #{amount},
                frozen_balance = frozen_balance + #{amount}
            WHERE id = #{userId}
              AND balance >= #{amount}
            """)
    int freezeBidFunds(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 释放被超越出价人的冻结资金：冻结金额 -> 可用余额
     *
     * @param userId 用户ID
     * @param amount 需释放金额
     * @return 影响行数，1=释放成功，0=冻结金额不足（异常）
     */
    @Update("""
            UPDATE users
            SET balance = balance + #{amount},
                frozen_balance = frozen_balance - #{amount}
            WHERE id = #{userId}
              AND frozen_balance >= #{amount}
            """)
    int releaseBidFunds(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 释放保证金（未中标/拍品取消）：冻结金额 -> 可用余额
     *
     * @param userId 用户ID
     * @param amount 保证金金额
     * @return 影响行数，1=释放成功，0=冻结金额不足（异常）
     */
    @Update("""
            UPDATE users
            SET balance = balance + #{amount},
                frozen_balance = frozen_balance - #{amount}
            WHERE id = #{userId}
              AND frozen_balance >= #{amount}
            """)
    int releaseDeposit(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 罚没保证金（中标超时未付）：只减冻结金额，资金不回到可用余额
     *
     * @param userId 用户ID
     * @param amount 保证金金额
     * @return 影响行数，1=罚没成功，0=冻结金额不足（异常）
     */
    @Update("""
            UPDATE users
            SET frozen_balance = frozen_balance - #{amount}
            WHERE id = #{userId}
              AND frozen_balance >= #{amount}
            """)
    int forfeitDeposit(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 结算冻结资金：只减冻结金额（资金完成支付结算，离开平台）
     *
     * @param userId 用户ID
     * @param amount 结算金额
     * @return 影响行数，1=结算成功，0=冻结金额不足（异常）
     */
    @Update("""
            UPDATE users
            SET frozen_balance = frozen_balance - #{amount}
            WHERE id = #{userId}
              AND frozen_balance >= #{amount}
            """)
    int settleFrozenFunds(@Param("userId") Long userId, @Param("amount") BigDecimal amount);

    /**
     * 支付成功结算：同时扣可用余额（尾款）与冻结金额（保证金抵扣），
     * 两者任一不足都会失败，不会出现部分结算
     *
     * @param userId        用户ID
     * @param depositAmount 保证金抵扣金额
     * @param payableAmount 尾款金额
     * @return 影响行数，1=结算成功，0=余额或冻结金额不足
     */
    @Update("""
            UPDATE users
            SET balance = balance - #{payableAmount},
                frozen_balance = frozen_balance - #{depositAmount}
            WHERE id = #{userId}
              AND balance >= #{payableAmount}
              AND frozen_balance >= #{depositAmount}
            """)
    int settleDepositAndTail(@Param("userId") Long userId,
                             @Param("depositAmount") BigDecimal depositAmount,
                             @Param("payableAmount") BigDecimal payableAmount);
}
