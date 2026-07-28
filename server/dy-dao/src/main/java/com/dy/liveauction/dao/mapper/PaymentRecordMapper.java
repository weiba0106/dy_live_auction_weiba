package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.PaymentRecord;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;

@Mapper
public interface PaymentRecordMapper extends BaseMapper<PaymentRecord> {

    @Select("""
            SELECT *
            FROM payment_records
            WHERE order_id = #{orderId}
              AND status IN (1, 2)
            ORDER BY id DESC
            LIMIT 1
            """)
    PaymentRecord selectActiveByOrder(@Param("orderId") Long orderId);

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

    @Select("""
            SELECT *
            FROM payment_records
            WHERE order_id = #{orderId}
            ORDER BY id DESC
            LIMIT 1
            """)
    PaymentRecord selectLatestByOrder(@Param("orderId") Long orderId);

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
