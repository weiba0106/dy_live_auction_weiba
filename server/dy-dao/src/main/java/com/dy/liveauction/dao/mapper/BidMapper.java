package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.Bid;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 出价账本 Mapper
 *
 * isValid 的“失效旧最高 -> 置新最高”两步操作需在同一事务内完成，
 * 保证任意时刻同一拍品至多一条 is_valid=1 的记录（业务不变量）
 */
@Mapper
public interface BidMapper extends BaseMapper<Bid> {

    /**
     * 按 requestId 判断该次出价是否已落库（幂等检查），
     * 重复请求/重复消费命中后直接返回已有结果而不重复插入
     *
     * @param itemId    拍品ID
     * @param requestId 出价请求唯一号
     * @return true=已存在该次出价
     */
    @Select("""
            SELECT EXISTS(
                SELECT 1
                FROM bids
                WHERE item_id = #{itemId}
                  AND request_id = #{requestId}
            )
            """)
    boolean existsByItemAndRequestId(
            @Param("itemId") Long itemId, @Param("requestId") String requestId);

    /**
     * 将某拍品当前有效出价置为无效（被新出价超越时调用）
     *
     * @param itemId 拍品ID
     * @return 影响行数，正常为 0 或 1
     */
    @Update("""
            UPDATE bids
            SET is_valid = 0
            WHERE item_id = #{itemId}
              AND is_valid = 1
            """)
    int invalidateActiveBids(@Param("itemId") Long itemId);

    /**
     * 将指定 requestId 的出价标记为当前有效（最高出价）
     *
     * @param itemId    拍品ID
     * @param requestId 出价请求唯一号
     * @return 影响行数，1=标记成功
     */
    @Update("""
            UPDATE bids
            SET is_valid = 1
            WHERE item_id = #{itemId}
              AND request_id = #{requestId}
            """)
    int markValidByItemAndRequestId(
            @Param("itemId") Long itemId, @Param("requestId") String requestId);
}
