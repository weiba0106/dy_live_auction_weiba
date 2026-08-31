package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.PaymentRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

/**
 * 支付流水 Mapper — 支付临界态的查询与 CAS 状态流转在此实现
 *
 * 状态码速查（见 PaymentStatus）：1=初始化 2=处理中 3=成功 4=失败
 * 5=已关闭 6=延迟成功 7=退款中 8=已退款
 */
@Mapper
public interface PaymentRecordMapper extends BaseMapper<PaymentRecord> {

    /**
     * 查询某订单当前未完成的支付单（初始化/处理中），
     * 用于重复点击支付时复用同一支付单（支付按钮幂等）
     *
     * @param orderId 订单ID
     * @return 最新未完成支付单，无则返回 null
     */
    @Select("""
            SELECT *
            FROM payment_records
            WHERE order_id = #{orderId}
              AND status IN (1, 2)
            ORDER BY id DESC
            LIMIT 1
            """)
    PaymentRecord selectActiveByOrder(@Param("orderId") Long orderId);

    /**
     * 同上但加行级悲观锁，用于超时关单等需要串行处理的写路径
     *
     * @param orderId 订单ID
     * @return 加了行锁的未完成支付单
     */
    @Select("""
            SELECT *
            FROM payment_records
            WHERE order_id = #{orderId}
              AND status IN (1, 2)
            ORDER BY id DESC
            LIMIT 1
            FOR UPDATE
            """)
    PaymentRecord selectActiveByOrderForUpdate(@Param("orderId") Long orderId);

    /**
     * 查询某订单最新的支付单（不限状态），用于展示支付状态
     *
     * @param orderId 订单ID
     * @return 最新支付单
     */
    @Select("""
            SELECT *
            FROM payment_records
            WHERE order_id = #{orderId}
            ORDER BY id DESC
            LIMIT 1
            """)
    PaymentRecord selectLatestByOrder(@Param("orderId") Long orderId);

    /**
     * 查询某用户在某订单上最新的支付单（不限状态）
     *
     * @param orderId 订单ID
     * @param userId  用户ID
     * @return 最新支付单
     */
    @Select("""
            SELECT *
            FROM payment_records
            WHERE order_id = #{orderId}
              AND user_id = #{userId}
            ORDER BY id DESC
            LIMIT 1
            """)
    PaymentRecord selectLatestByOrderAndUser(
            @Param("orderId") Long orderId, @Param("userId") Long userId);

    /**
     * 查询可被演示控制的支付单（初始化/处理中/已关闭，status IN 1,2,5），
     * 仅供模拟支付网关使用，生产关闭 simulation-control-enabled 后不走此路径
     *
     * @param orderId 订单ID
     * @param userId  用户ID
     * @return 可控制的支付单
     */
    @Select("""
            SELECT *
            FROM payment_records
            WHERE order_id = #{orderId}
              AND user_id = #{userId}
              AND status IN (1, 2, 5)
            ORDER BY id DESC
            LIMIT 1
            """)
    PaymentRecord selectControllableByOrderAndUser(
            @Param("orderId") Long orderId, @Param("userId") Long userId);

    /**
     * 同 selectLatestByOrderAndUser 但加行级悲观锁，
     * 用于支付回调处理时串行化同一支付单的状态变更
     *
     * @param orderId 订单ID
     * @param userId  用户ID
     * @return 加了行锁的最新支付单
     */
    @Select("""
            SELECT *
            FROM payment_records
            WHERE order_id = #{orderId}
              AND user_id = #{userId}
            ORDER BY id DESC
            LIMIT 1
            FOR UPDATE
            """)
    PaymentRecord selectLatestByOrderAndUserForUpdate(
            @Param("orderId") Long orderId, @Param("userId") Long userId);

    /**
     * CAS 支付流水状态流转：仅当当前状态=fromStatus 时才流转，
     * 并按目标状态自动写 paid_at（成功/延迟成功）或 closed_at（失败/关闭）
     *
     * @param payNo      支付单业务号
     * @param fromStatus 期望的当前状态
     * @param toStatus   目标状态（见 PaymentStatus）
     * @param changedAt  状态变更时间
     * @return 影响行数，1=流转成功，0=已被其他回调/任务处理（幂等）
     */
    @Update("""
            UPDATE payment_records
            SET status = #{toStatus},
                paid_at = CASE
                    WHEN #{toStatus} IN (3, 6) THEN #{changedAt}
                    ELSE paid_at
                END,
                closed_at = CASE
                    WHEN #{toStatus} IN (4, 5) THEN #{changedAt}
                    ELSE closed_at
                END,
                updated_at = #{changedAt}
            WHERE pay_no = #{payNo}
              AND status = #{fromStatus}
            """)
    int transitionStatus(@Param("payNo") String payNo,
                         @Param("fromStatus") Integer fromStatus,
                         @Param("toStatus") Integer toStatus,
                         @Param("changedAt") LocalDateTime changedAt);

    /**
     * 修改模拟支付结果（仅演示环境）：只能改未终态的支付单，
     * 且需 payNo/orderId/userId 三元组匹配，防止越权修改他人支付单
     *
     * @param payNo   支付单业务号
     * @param orderId 订单ID
     * @param userId  用户ID
     * @param result  模拟结果：SUCCESS/PROCESSING/FAILED
     * @return 影响行数，1=修改成功，0=支付单不存在或已终态
     */
    @Update("""
            UPDATE payment_records
            SET simulated_result = #{result},
                updated_at = NOW(3)
            WHERE pay_no = #{payNo}
              AND order_id = #{orderId}
              AND user_id = #{userId}
              AND status IN (1, 2, 5)
            """)
    int updateSimulatedResult(@Param("payNo") String payNo,
                              @Param("orderId") Long orderId,
                              @Param("userId") Long userId,
                              @Param("result") String result);
}
