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

/**
 * 报名/保证金 Mapper
 *
 * 状态流转一律通过 transitionStatus 的 CAS 条件 UPDATE，
 * 影响行数为 1 才执行后续资金动作，重复任务不会重复释放/罚没
 */
@Mapper
public interface AuctionRegistrationMapper extends BaseMapper<AuctionRegistration> {

    /**
     * 查询某用户对某拍品的报名记录（唯一键 item_id+user_id 保证最多一条）
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @return 报名记录，未报名返回 null
     */
    @Select("SELECT * FROM auction_registrations WHERE item_id = #{itemId} AND user_id = #{userId} LIMIT 1")
    AuctionRegistration selectByItemAndUser(@Param("itemId") Long itemId, @Param("userId") Long userId);

    /**
     * 查询某拍品下所有保证金仍在冻结状态的报名（status=1），
     * 用于流拍/取消后批量释放、成交后结算
     *
     * @param itemId 拍品ID
     * @return 冻结中的报名列表
     */
    @Select("SELECT * FROM auction_registrations WHERE item_id = #{itemId} AND status = 1")
    List<AuctionRegistration> selectFrozenByItem(@Param("itemId") Long itemId);

    /**
     * 查询某用户的全部报名记录，按报名时间倒序
     *
     * @param userId 用户ID
     * @return 报名记录列表
     */
    @Select("SELECT * FROM auction_registrations WHERE user_id = #{userId} ORDER BY id DESC")
    List<AuctionRegistration> selectByUser(@Param("userId") Long userId);

    /**
     * 统计某拍品的报名人数（含已释放，反映热度）
     *
     * @param itemId 拍品ID
     * @return 报名总人数
     */
    @Select("SELECT COUNT(*) FROM auction_registrations WHERE item_id = #{itemId}")
    long countByItem(@Param("itemId") Long itemId);

    /**
     * 汇总某拍品当前冻结中的保证金总额
     *
     * @param itemId 拍品ID
     * @return 冻结保证金总额，无记录时返回 0
     */
    @Select("SELECT COALESCE(SUM(deposit_amount), 0) FROM auction_registrations WHERE item_id = #{itemId} AND status = 1")
    BigDecimal sumFrozenByItem(@Param("itemId") Long itemId);

    /**
     * CAS 保证金状态流转：仅当当前状态=fromStatus 时才流转，
     * 并按目标状态自动写对应终态时间戳（released_at/offset_at/forfeited_at）
     *
     * @param id         报名记录ID
     * @param fromStatus 期望的当前状态
     * @param toStatus   目标状态（见 RegistrationStatus）
     * @param changedAt  状态变更时间
     * @return 影响行数，1=流转成功，0=已被其他任务处理（幂等）
     */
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
