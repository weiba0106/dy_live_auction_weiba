package com.dy.liveauction.service.auction.state;

import com.dy.liveauction.dao.entity.AuctionItem;
import lombok.extern.slf4j.Slf4j;

import java.util.Map;

/**
 * 竞拍状态机 —— 根据商品当前状态码，找到对应的状态对象，委托执行操作
 *
 * 核心思路：不存 currentState 字段，每次操作都从 item.status 重新解析状态，
 * 这样天然保证多线程并发安全（每次拿到最新状态）
 *
 * 状态码映射：
 *   1 = PENDING   待开始
 *   2 = ACTIVE    进行中
 *   3 = ENDED     已结束（无人出价）
 *   4 = SOLD      已售出
 *   5 = CANCELLED 已取消
 */
@Slf4j
public class AuctionStateMachine {

    private static final Map<Integer, AuctionState> STATE_MAP = Map.of(
            1, PendingState.INSTANCE,
            2, ActiveState.INSTANCE,
            3, EndedState.INSTANCE,
            4, SoldState.INSTANCE,
            5, CancelledState.INSTANCE
    );

    /**
     * 根据状态码解析状态对象
     *
     * @param statusCode 状态码（1-5）
     * @return 对应的状态对象
     * @throws IllegalArgumentException 未知状态码
     */
    public static AuctionState resolve(int statusCode) {
        AuctionState state = STATE_MAP.get(statusCode);
        if (state == null) {
            throw new IllegalArgumentException("未知竞拍状态: " + statusCode);
        }
        return state;
    }

    /**
     * 开始竞拍
     *
     * 触发条件：商家手动开始拍卖
     * 状态流转：PENDING → ACTIVE
     *
     * @param item 拍品（会被修改）
     */
    public void start(AuctionItem item) {
        AuctionState current = resolve(item.getStatus());
        AuctionState next = current.start(item);
        log.info("竞拍[{}] 状态变更: {} -> {}", item.getId(), current.code(), next.code());
    }

    /**
     * 取消竞拍
     *
     * 触发条件：商家取消拍卖
     * 状态流转：
     *   - PENDING → CANCELLED
     *   - ACTIVE → CANCELLED
     *
     * @param item   拍品（会被修改）
     * @param reason 取消原因
     */
    public void cancel(AuctionItem item, String reason) {
        AuctionState current = resolve(item.getStatus());
        AuctionState next = current.cancel(item, reason);
        log.info("竞拍[{}] 状态变更: {} -> {}, 原因: {}",
                item.getId(), current.code(), next.code(), reason);
    }

    /**
     * 结束竞拍
     *
     * 触发条件：拍卖时间到期
     * 状态流转：ACTIVE → ENDED 或 ACTIVE → SOLD
     *
     * @param item 拍品（会被修改）
     */
    public void end(AuctionItem item) {
        AuctionState current = resolve(item.getStatus());
        AuctionState next = current.end(item);
        log.info("竞拍[{}] 状态变更: {} -> {}, 赢家: {}",
                item.getId(), current.code(), next.code(), item.getWinnerId());
    }

    /**
     * 判断是否可出价
     *
     * 只有 ACTIVE 状态的拍卖可以出价
     *
     * @param item 拍品
     * @return 是否可出价
     */
    public boolean canBid(AuctionItem item) {
        return item.getStatus() == ActiveState.INSTANCE.code();
    }
}
