package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.AuctionItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AuctionItemMapper extends BaseMapper<AuctionItem> {

    @Select("SELECT * FROM auction_items WHERE id = #{itemId} FOR UPDATE")
    AuctionItem selectByIdForUpdate(@Param("itemId") Long itemId);

    @Select("""
            SELECT id
            FROM auction_items
            WHERE status = 2
              AND actual_end_time <= #{before}
            ORDER BY actual_end_time
            LIMIT #{limit}
            """)
    List<Long> selectActiveRecoveryCandidates(
            @Param("before") LocalDateTime before, @Param("limit") int limit);

    @Update("""
            UPDATE auction_items
            SET start_time = #{startTime},
                planned_end_time = #{plannedEndTime},
                actual_end_time = #{actualEndTime},
                status = 2
            WHERE id = #{itemId}
              AND status = 1
            """)
    int startIfPending(@Param("itemId") Long itemId,
                       @Param("startTime") LocalDateTime startTime,
                       @Param("plannedEndTime") LocalDateTime plannedEndTime,
                       @Param("actualEndTime") LocalDateTime actualEndTime);

    @Update("""
            UPDATE auction_items
            SET current_price = #{newPrice},
                current_bidder_id = #{userId},
                bid_count = bid_count + 1,
                actual_end_time = #{actualEndTime}
            WHERE id = #{itemId}
              AND status = 2
              AND current_price = #{oldPrice}
              AND actual_end_time > #{now}
            """)
    int updateBidIfCurrent(@Param("itemId") Long itemId,
                           @Param("oldPrice") BigDecimal oldPrice,
                           @Param("newPrice") BigDecimal newPrice,
                           @Param("userId") Long userId,
                           @Param("actualEndTime") LocalDateTime actualEndTime,
                           @Param("now") LocalDateTime now);

    @Update("""
            UPDATE auction_items
            SET current_price = #{newPrice},
                current_bidder_id = #{userId},
                bid_count = GREATEST(bid_count, #{bidCount}),
                actual_end_time = #{actualEndTime}
            WHERE id = #{itemId}
              AND status = 2
              AND current_price < #{newPrice}
            """)
    int updateBidSnapshotIfHigher(@Param("itemId") Long itemId,
                                  @Param("newPrice") BigDecimal newPrice,
                                  @Param("userId") Long userId,
                                  @Param("bidCount") Integer bidCount,
                                  @Param("actualEndTime") LocalDateTime actualEndTime);

    @Update("""
            UPDATE auction_items
            SET redis_version = #{redisVersion},
                current_price = #{newPrice},
                current_bidder_id = #{userId},
                bid_count = #{bidCount},
                actual_end_time = #{actualEndTime}
            WHERE id = #{itemId}
              AND redis_version < #{redisVersion}
              AND status IN (1, 2)
            """)
    int updateSnapshotIfNewer(@Param("itemId") Long itemId,
                              @Param("redisVersion") Long redisVersion,
                              @Param("newPrice") BigDecimal newPrice,
                              @Param("userId") Long userId,
                              @Param("bidCount") Integer bidCount,
                              @Param("actualEndTime") LocalDateTime actualEndTime);

}
