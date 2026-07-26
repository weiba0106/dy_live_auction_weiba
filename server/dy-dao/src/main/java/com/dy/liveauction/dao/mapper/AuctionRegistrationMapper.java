package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface AuctionRegistrationMapper extends BaseMapper<AuctionRegistration> {

    @Select("SELECT * FROM auction_registrations WHERE item_id = #{itemId} AND user_id = #{userId} LIMIT 1")
    AuctionRegistration selectByItemAndUser(@Param("itemId") Long itemId, @Param("userId") Long userId);

    @Select("SELECT * FROM auction_registrations WHERE item_id = #{itemId} AND status = 1")
    List<AuctionRegistration> selectFrozenByItem(@Param("itemId") Long itemId);

    @Select("SELECT * FROM auction_registrations WHERE user_id = #{userId} ORDER BY id DESC")
    List<AuctionRegistration> selectByUser(@Param("userId") Long userId);

    @Select("SELECT COUNT(*) FROM auction_registrations WHERE item_id = #{itemId}")
    long countByItem(@Param("itemId") Long itemId);

    @Select("SELECT COALESCE(SUM(deposit_amount), 0) FROM auction_registrations WHERE item_id = #{itemId} AND status = 1")
    BigDecimal sumFrozenByItem(@Param("itemId") Long itemId);

    @Update("""
            UPDATE auction_registrations
            SET status = #{toStatus},
                released_at = CASE WHEN #{toStatus} = 2 THEN #{changedAt} ELSE released_at END,
                offset_at = CASE WHEN #{toStatus} = 3 THEN #{changedAt} ELSE offset_at END,
                forfeited_at = CASE WHEN #{toStatus} = 4 THEN #{changedAt} ELSE forfeited_at END,
                updated_at = #{changedAt}
            WHERE id = #{id}
              AND status = #{fromStatus}
            """)
    int transitionStatus(@Param("id") Long id, @Param("fromStatus") Integer fromStatus,
                         @Param("toStatus") Integer toStatus, @Param("changedAt") LocalDateTime changedAt);
}
