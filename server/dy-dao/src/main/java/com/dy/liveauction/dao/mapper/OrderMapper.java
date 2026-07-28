package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.Order;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface OrderMapper extends BaseMapper<Order> {

    @Select("SELECT * FROM orders WHERE item_id = #{itemId} LIMIT 1")
    Order selectByItemId(@Param("itemId") Long itemId);

    @Select("SELECT * FROM orders WHERE id = #{orderId} FOR UPDATE")
    Order selectByIdForUpdate(@Param("orderId") Long orderId);

    @Update("""
            UPDATE orders
            SET status = #{toStatus},
                version = version + 1,
                paid_at = CASE WHEN #{toStatus} = 2 THEN NOW(3) ELSE paid_at END,
                closed_at = CASE WHEN #{toStatus} = 3 THEN NOW(3) ELSE closed_at END,
                updated_at = NOW(3)
            WHERE id = #{orderId}
              AND status = #{fromStatus}
              AND version = #{expectedVersion}
            """)
    int transition(@Param("orderId") Long orderId,
                   @Param("fromStatus") int fromStatus,
                   @Param("toStatus") int toStatus,
                   @Param("expectedVersion") long expectedVersion);

    @Select("""
            SELECT *
            FROM orders
            WHERE (status IN (1, 4) AND pay_deadline <= #{now})
               OR (status = 5 AND protect_until <= #{now})
            ORDER BY CASE WHEN status = 5 THEN protect_until ELSE pay_deadline END,
                     id
            LIMIT #{limit}
            """)
    List<Order> selectPaymentRecoveryCandidates(
            @Param("now") LocalDateTime now, @Param("limit") int limit);
}
