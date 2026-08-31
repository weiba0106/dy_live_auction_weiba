package com.dy.liveauction.service.auction.settlement;

import com.dy.liveauction.dao.entity.Order;

import java.time.LocalDateTime;

/**
 * 竞拍结算服务接口 — 到期拍品的原子关拍 + 保证金处置 + 订单生成
 */
public interface AuctionSettlementService {

    /**
     * 结算到期拍品（幂等，可被调度器/RabbitMQ/管理端多路径重复触发）
     *
     * @param itemId    拍品ID
     * @param settledAt 结算时刻
     * @return 成交时创建的订单；流拍/未到期/已结算返回 null
     */
    Order settleDueAuction(Long itemId, LocalDateTime settledAt);
}
