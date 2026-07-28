package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.Bid;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

@Mapper
public interface BidMapper extends BaseMapper<Bid> {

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

    @Update("""
            UPDATE bids
            SET is_valid = 0
            WHERE item_id = #{itemId}
              AND is_valid = 1
            """)
    int invalidateActiveBids(@Param("itemId") Long itemId);

    @Update("""
            UPDATE bids
            SET is_valid = 1
            WHERE item_id = #{itemId}
              AND request_id = #{requestId}
            """)
    int markValidByItemAndRequestId(
            @Param("itemId") Long itemId, @Param("requestId") String requestId);
}
