package com.dy.liveauction.service.auction.state;

import com.dy.liveauction.dao.entity.AuctionItem;
import java.time.LocalDateTime;

/**
 * 待开始状态 —— 主播刚发布，尚未启动
 *
 * 允许操作：start()     -> ACTIVE
 * 允许操作：cancel()    -> CANCELLED
 * 禁止操作：end()
 */
public class PendingState implements AuctionState {

    static final PendingState INSTANCE = new PendingState();

    /**
     * 开始竞拍：记录开始时间，计算计划结束时间（开始时间 + 时长），置为 ACTIVE
     *
     * @param item 拍品实体
     * @return 下一状态 ActiveState
     */
    @Override
    public AuctionState start(AuctionItem item) {
        item.setStartTime(LocalDateTime.now());
        item.setPlannedEndTime(LocalDateTime.now().plusMinutes(item.getDurationMinutes()));
        item.setActualEndTime(item.getPlannedEndTime());
        item.setStatus(ActiveState.INSTANCE.code());
        return ActiveState.INSTANCE;
    }

    /**
     * 取消竞拍：记录取消原因，置为 CANCELLED
     *
     * @param item   拍品实体
     * @param reason 取消原因
     * @return 下一状态 CancelledState
     */
    @Override
    public AuctionState cancel(AuctionItem item, String reason) {
        item.setCancelReason(reason);
        item.setStatus(CancelledState.INSTANCE.code());
        return CancelledState.INSTANCE;
    }

    @Override
    public int code() {
        return 1;
    }
}
