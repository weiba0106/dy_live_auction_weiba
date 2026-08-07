package com.dy.liveauction.service.auction.state;

import com.dy.liveauction.dao.entity.AuctionItem;

/**
 * 竞拍中状态 —— 用户正在出价
 *
 * 状态码：2
 *
 * 允许的操作：
 *   - cancel() -> CANCELLED（商家取消拍卖）
 *   - end()    -> SOLD/ENDED（拍卖时间到期）
 *
 * 禁止的操作：
 *   - start()（已经在进行中）
 *
 * 结束时的状态判断：
 *   - 有胜者（currentBidderId 不为空）→ SOLD
 *   - 无胜者（流拍）→ ENDED
 */
public class ActiveState implements AuctionState {

    static final ActiveState INSTANCE = new ActiveState();

    @Override
    public AuctionState cancel(AuctionItem item, String reason) {
        item.setCancelReason(reason);
        item.setStatus(CancelledState.INSTANCE.code());
        return CancelledState.INSTANCE;
    }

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
