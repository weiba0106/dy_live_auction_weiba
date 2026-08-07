package com.dy.liveauction.service.auction.state;

import com.dy.liveauction.dao.entity.AuctionItem;

/**
 * 竞拍状态接口 —— 每个具体状态实现此接口，
 * 只编写自己允许的操作，不允许的操作直接抛异常
 *
 * 设计模式：状态模式
 * 
 * 核心思想：
 *   - 每个状态知道自己能做什么、不能做什么
 *   - 非法操作直接抛出 IllegalStateException
 *   - 状态转换在状态内部完成，返回下一个状态对象
 *
 * @see PendingState  待开始
 * @see ActiveState   进行中
 * @see EndedState    已结束
 * @see SoldState     已售出
 * @see CancelledState 已取消
 */
public interface AuctionState {

    /**
     * 开始竞拍
     *
     * @param item 拍品（会被修改）
     * @return 下一个状态
     * @throws IllegalStateException 当前状态不允许此操作
     */
    default AuctionState start(AuctionItem item) {
        throw new IllegalStateException("当前状态不允许开始竞拍");
    }

    /**
     * 取消竞拍
     *
     * @param item   拍品（会被修改）
     * @param reason 取消原因
     * @return 下一个状态
     * @throws IllegalStateException 当前状态不允许此操作
     */
    default AuctionState cancel(AuctionItem item, String reason) {
        throw new IllegalStateException("当前状态不允许取消竞拍");
    }

    /**
     * 结束竞拍
     *
     * @param item 拍品（会被修改）
     * @return 下一个状态
     * @throws IllegalStateException 当前状态不允许此操作
     */
    default AuctionState end(AuctionItem item) {
        throw new IllegalStateException("当前状态不允许结束竞拍");
    }

    /**
     * 获取数据库对应的状态码
     *
     * @return 状态码（1-5）
     */
    int code();
}
