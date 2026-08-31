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

/**
 * 拍品 Mapper — 竞拍核心表的并发控制全部靠这里的条件 UPDATE 实现
 *
 * 设计原则：所有状态变更都是 CAS 式（UPDATE ... WHERE 旧状态/旧版本），
 * 影响行数为 1 才代表抢到状态，为 0 则说明已被其他线程/事件处理，
 * 调用方必须重查而非继续执行后续动作
 */
@Mapper
public interface AuctionItemMapper extends BaseMapper<AuctionItem> {

    /**
     * 查询所有未结束的拍品（待开始/进行中），用于 Redis 状态恢复对账
     *
     * @return 未结束拍品列表，按 id 升序
     */
    @Select("""
            SELECT *
            FROM auction_items
            WHERE status IN (1, 2)
            ORDER BY id
            """)
    List<AuctionItem> selectOpenAuctions();

    /**
     * 行级悲观锁查询，必须在事务内使用；
     * 用于需要串行化处理同一拍品的关键路径（如结束结算）
     *
     * @param itemId 拍品ID
     * @return 加了行锁的拍品记录
     */
    @Select("SELECT * FROM auction_items WHERE id = #{itemId} FOR UPDATE")
    AuctionItem selectByIdForUpdate(@Param("itemId") Long itemId);

    /**
     * 扫描进行中的拍品中实际结束时间已过的候选（DB 兜底扫描），
     * 防止 Redis end:zset 丢失到期任务；按结束时间升序批量处理
     *
     * @param before 截止时间，actual_end_time <= before 才返回
     * @param limit  单次扫描上限，避免大事务
     * @return 待关拍的拍品ID列表
     */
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

    /**
     * CAS 开始竞拍：仅当 status=1（待开始）时才置为 2（进行中）并写入起止时间
     *
     * @return 影响行数，1=成功开始，0=已被开始或取消
     */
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

    /**
     * DB-CAS 出价模式的核心 SQL：乐观锁更新当前价
     *
     * 关键条件：status=2 且 current_price 等于读到的旧价且未超时，
     * 任一条件不满足影响行数为 0，出价失败需重试
     *
     * @param oldPrice      出价前读到的当前价（CAS 基线）
     * @param newPrice      本次出价金额
     * @param actualEndTime 新的实际结束时间（可能被延时）
     * @return 影响行数，1=出价成功，0=价格已变/已结束
     */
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

    /**
     * “更高价才更新”的快照回写：只有 newPrice 高于 DB 当前价才覆盖，
     * 防止旧事件覆盖新价格；bidCount 取两者较大值
     *
     * @return 影响行数，0=已有更高出价或已结束
     */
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

    /**
     * 基于 Redis 裁决层 version 的快照回写：仅当 redisVersion 更新时才覆盖
     * MySQL 实时状态，天然抵御乱序事件（旧 version 的事件到达时影响行数为 0）
     *
     * @param redisVersion Redis Lua 裁决后递增的版本号
     * @return 影响行数，0=DB 已是更新版本
     */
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

    /**
     * CAS 取消待开始的拍品：仅 status=1 时才置为已取消
     *
     * @param itemId 拍品ID
     * @param reason 取消原因
     * @return 影响行数，1=取消成功，0=已开始或已取消
     */
    @Update("""
            UPDATE auction_items
            SET status = 5,
                winner_id = NULL,
                cancel_reason = #{reason}
            WHERE id = #{itemId}
              AND status = 1
            """)
    int cancelPendingIfPending(
            @Param("itemId") Long itemId, @Param("reason") String reason);

    /**
     * 以 Redis 终态快照取消进行中的拍品：同步写回快照并置为已取消，
     * 仅在 redisVersion 不旧于 DB 时才生效，避免用旧快照覆盖新状态
     *
     * @return 影响行数，0=DB 已是更新快照或已终态
     */
    @Update("""
            UPDATE auction_items
            SET status = 5,
                winner_id = NULL,
                cancel_reason = #{reason},
                current_price = #{currentPrice},
                current_bidder_id = #{currentBidderId},
                bid_count = #{bidCount},
                actual_end_time = #{actualEndTime},
                redis_version = #{redisVersion}
            WHERE id = #{itemId}
              AND status IN (1, 2)
              AND COALESCE(redis_version, 0) <= #{redisVersion}
            """)
    int cancelOpenFromSnapshot(
            @Param("itemId") Long itemId,
            @Param("reason") String reason,
            @Param("currentPrice") BigDecimal currentPrice,
            @Param("currentBidderId") Long currentBidderId,
            @Param("bidCount") Integer bidCount,
            @Param("actualEndTime") LocalDateTime actualEndTime,
            @Param("redisVersion") Long redisVersion);

    /**
     * 以 Redis 终态快照落终（成交/流拍）：写回快照与 winnerId，
     * status 由调用方传入（3=流拍，4=成交）；同样受 redisVersion 版本保护
     *
     * @return 影响行数，0=DB 已是更新快照或已终态（幂等保护）
     */
    @Update("""
            UPDATE auction_items
            SET status = #{status},
                winner_id = #{winnerId},
                current_price = #{currentPrice},
                current_bidder_id = #{currentBidderId},
                bid_count = #{bidCount},
                actual_end_time = #{actualEndTime},
                redis_version = #{redisVersion}
            WHERE id = #{itemId}
              AND status IN (1, 2)
              AND COALESCE(redis_version, 0) <= #{redisVersion}
            """)
    int finalizeOpenFromSnapshot(
            @Param("itemId") Long itemId,
            @Param("status") Integer status,
            @Param("winnerId") Long winnerId,
            @Param("currentPrice") BigDecimal currentPrice,
            @Param("currentBidderId") Long currentBidderId,
            @Param("bidCount") Integer bidCount,
            @Param("actualEndTime") LocalDateTime actualEndTime,
            @Param("redisVersion") Long redisVersion);

}
