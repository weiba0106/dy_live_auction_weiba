package com.dy.liveauction.service.fund;

/**
 * 保证金结算服务接口 — 冻结保证金的解冻/抵扣/没收
 * 所有状态流转都是 CAS 式（FROZEN → 目标态），重复调用幂等
 */
public interface DepositSettlementService {

    /**
     * 解冻单个用户的报名保证金（FROZEN → RELEASED，余额返还）
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @param reason 解冻原因（流水备注）
     */
    void release(Long itemId, Long userId, String reason);

    /**
     * 解冻拍品下全部冻结中的报名保证金（取消/流拍场景）
     *
     * @param itemId 拍品ID
     * @param reason 解冻原因
     */
    void releaseAll(Long itemId, String reason);

    /**
     * 解冻除中标人外的全部报名保证金（成交场景）
     *
     * @param itemId   拍品ID
     * @param winnerId 中标人用户ID（保留其保证金待抵扣）
     * @param reason   解冻原因
     */
    void releaseLosers(Long itemId, Long winnerId, String reason);

    /**
     * 中标人保证金抵扣货款（FROZEN → OFFSET，支付成功时调用）
     *
     * @param orderId 订单ID
     */
    void offsetWinner(Long orderId);

    /**
     * 中标人保证金没收（FROZEN → FORFEITED，超时未支付违约时调用）
     *
     * @param orderId 订单ID
     */
    void forfeitWinner(Long orderId);
}
