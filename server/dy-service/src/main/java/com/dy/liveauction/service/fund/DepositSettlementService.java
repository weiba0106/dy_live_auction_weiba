package com.dy.liveauction.service.fund;

/**
 * 保证金结算服务接口
 *
 * 处理拍卖涉及的各类保证金操作：
 *   - 释放：退还冻结的保证金
 *   - 抵扣：胜者保证金转为订单金额
 *   - 没收：胜者违约，保证金被没收
 *
 * 状态流转（报名状态）：
 *   FROZEN（冻结）→ RELEASED（释放）
 *                    → OFFSET（抵扣）
 *                    → FORFEITED（没收）
 */
public interface DepositSettlementService {

    /**
     * 释放单个用户的保证金
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @param reason 释放原因（如AUCTION_CANCELLED、AUCTION_UNSOLD）
     */
    void release(Long itemId, Long userId, String reason);

    /**
     * 释放拍品所有报名者的保证金
     *
     * 适用场景：
     *   - 拍卖取消（cancel）
     *   - 拍卖流拍（无胜者）
     *
     * @param itemId 拍品ID
     * @param reason 释放原因
     */
    void releaseAll(Long itemId, String reason);

    /**
     * 释放失败者的保证金（保留胜者）
     *
     * 适用场景：拍卖成功后，退还失败者的保证金
     *
     * @param itemId    拍品ID
     * @param winnerId  胜者ID
     * @param reason    释放原因（如AUCTION_LOST）
     */
    void releaseLosers(Long itemId, Long winnerId, String reason);

    /**
     * 抵扣胜者保证金（转为订单金额）
     *
     * 适用场景：买家完成付款，保证金用于抵扣订单金额
     *
     * 状态流转：FROZEN → OFFSET
     *
     * @param orderId 订单ID
     */
    void offsetWinner(Long orderId);

    /**
     * 没收胜者保证金
     *
     * 适用场景：买家违约，保证金被没收
     *
     * 状态流转：FROZEN → FORFEITED
     *
     * @param orderId 订单ID
     */
    void forfeitWinner(Long orderId);
}
