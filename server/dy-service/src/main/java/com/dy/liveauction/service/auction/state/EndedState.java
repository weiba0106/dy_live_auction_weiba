package com.dy.liveauction.service.auction.state;

/**
 * 已结束状态（流拍）—— 竞拍结束但无人出价
 *
 * 状态码：3
 *
 * 特征：终态，不可逆转
 *
 * 允许的操作：无（所有操作都抛 IllegalStateException）
 *
 * 进入条件：
 *   - ACTIVE → ENDED（拍卖时间到期，无人出价）
 */
public class EndedState implements AuctionState {

    static final EndedState INSTANCE = new EndedState();

    @Override
    public int code() {
        return 3;
    }
}
