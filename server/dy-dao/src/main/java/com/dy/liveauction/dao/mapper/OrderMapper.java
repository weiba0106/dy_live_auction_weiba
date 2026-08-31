package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.Order;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单 Mapper — 支付临界态的 CAS 抢状态在此实现
 *
 * 设计原则：支付回调与超时关单可能并发到达，
 * 通过 transition 的条件 UPDATE 保证同一时刻只有一方抢到状态变更权
 */
@Mapper
public interface OrderMapper extends BaseMapper<Order> {

    /**
     * 按拍品查订单（同一拍品最多一张订单，由成交幂等保证）
     *
     * @param itemId 拍品ID
     * @return 该拍品的订单，不存在返回 null
     */
    @Select("SELECT * FROM orders WHERE item_id = #{itemId} LIMIT 1")
    Order selectByItemId(@Param("itemId") Long itemId);

    /**
     * 行级悲观锁查询订单，必须在事务内使用
     *
     * @param orderId 订单ID
     * @return 加了行锁的订单记录
     */
    @Select("SELECT * FROM orders WHERE id = #{orderId} FOR UPDATE")
    Order selectByIdForUpdate(@Param("orderId") Long orderId);

    /**
     * CAS 状态流转：仅当当前状态=fromStatus 且乐观锁版本匹配时才流转，
     * 同时 version+1；成功时按目标状态自动写 paid_at/closed_at
     *
     * @param orderId         订单ID
     * @param fromStatus      期望的当前状态
     * @param toStatus        目标状态
     * @param expectedVersion 读取时拿到的乐观锁版本号
     * @return 影响行数，1=抢到状态流转权，0=已被其他线程处理
     */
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

    /**
     * 扫描支付临界态订单（DB 兜底扫描，防止 Redis 超时队列丢任务）：
     *   - 待支付/支付中 且已过 pay_deadline 的订单
     *   - 支付确认中 且已过 protect_until 保护期的订单
     *
     * @param now   当前时间
     * @param limit 单次扫描上限
     * @return 需要超时处理的订单列表
     */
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
