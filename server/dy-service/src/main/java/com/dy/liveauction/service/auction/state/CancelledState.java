package com.dy.liveauction.service.auction.state;

/**
 * 已取消状态 —— 主播手动取消
 *
 * 状态码：5
 *
 * 特征：终态，不可逆转
 *
 * 允许的操作：无（所有操作都抛 IllegalStateException）
 *
 * 进入条件：
 *   - PENDING → CANCELLED（商家在拍卖开始前取消）
 *   - ACTIVE → CANCELLED（商家在拍卖进行中取消）
 */
public class CancelledState implements AuctionState {

    static final CancelledState INSTANCE = new CancelledState();

    @Override
    public int code() {
        return 5;
    }
}
