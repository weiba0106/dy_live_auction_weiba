package com.dy.liveauction.service.auction.state;

/**
 * 已成交状态 —— 竞拍成功，有人出价并胜出
 *
 * 状态码：4
 *
 * 特征：终态，不可逆转
 *
 * 允许的操作：无（所有操作都抛 IllegalStateException）
 *
 * 进入条件：
 *   - ACTIVE → SOLD（拍卖时间到期，有胜者）
 *   - ACTIVE → SOLD（达到封顶价，立即成交）
 */
public class SoldState implements AuctionState {

    static final SoldState INSTANCE = new SoldState();

    @Override
    public int code() {
        return 4;
    }
}
