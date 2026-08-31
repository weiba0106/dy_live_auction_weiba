package com.dy.liveauction.service.auction.state;

import com.dy.liveauction.dao.entity.AuctionItem;

/**
 * 竞拍中状态 —— 用户正在出价
 *
 * 允许操作：cancel()    -> CANCELLED
 * 允许操作：end()       -> SOLD / ENDED
 * 禁止操作：start()
 */
public class ActiveState implements AuctionState {

    static final ActiveState INSTANCE = new ActiveState();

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

    /**
     * 结束竞拍：有最高出价人→SOLD（记录中标人），无人出价→ENDED（流拍）
     *
     * @param item 拍品实体
     * @return 下一状态 SoldState 或 EndedState
     */
    @Override
    public AuctionState end(AuctionItem item) {
        if (item.getCurrentBidderId() != null && item.getCurrentBidderId() > 0) {
            item.setWinnerId(item.getCurrentBidderId());
            item.setStatus(SoldState.INSTANCE.code());
            return SoldState.INSTANCE;
        }
        item.setStatus(EndedState.INSTANCE.code());
        return EndedState.INSTANCE;
    }

    @Override
    public int code() {
        return 2;
    }
}
