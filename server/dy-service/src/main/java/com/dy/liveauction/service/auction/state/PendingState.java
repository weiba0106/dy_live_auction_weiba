package com.dy.liveauction.service.auction.state;

import com.dy.liveauction.dao.entity.AuctionItem;
import java.time.LocalDateTime;

/**
 * 待开始状态 —— 主播刚发布，尚未启动
 *
 * 状态码：1
 *
 * 允许的操作：
 *   - start()  -> ACTIVE（开始竞拍）
 *   - cancel() -> CANCELLED（取消拍卖）
 *
 * 禁止的操作：
 *   - end()（必须先start）
 *
 * 状态转换时设置的时间：
 *   - startTime：开始时间（当前时间）
 *   - plannedEndTime：计划结束时间（当前时间 + 持续分钟数）
 *   - actualEndTime：实际结束时间（等于计划结束时间）
 */
public class PendingState implements AuctionState {

    static final PendingState INSTANCE = new PendingState();

    @Override
    public AuctionState start(AuctionItem item) {
        item.setStartTime(LocalDateTime.now());
        item.setPlannedEndTime(LocalDateTime.now().plusMinutes(item.getDurationMinutes()));
        item.setActualEndTime(item.getPlannedEndTime());
        item.setStatus(ActiveState.INSTANCE.code());
        return ActiveState.INSTANCE;
    }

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
