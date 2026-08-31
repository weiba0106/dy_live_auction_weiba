package com.dy.liveauction.service.order;

import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.Order;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单服务接口 — 成交结算订单的创建与查询
 */
public interface OrderService {

    /**
     * 创建结算订单（幂等：同一拍品只有一单，重复调用返回已有单）
     *
     * @param item                拍品实体（必须已成交且中标人匹配）
     * @param winnerRegistration  中标人的冻结报名记录（提供保证金金额）
     * @param settledAt           结算时刻（用于计算支付截止时间）
     * @return 订单实体
     */
    Order createSettlementOrder(
            AuctionItem item,
            AuctionRegistration winnerRegistration,
            LocalDateTime settledAt);

    /**
     * 按拍品ID查订单（幂等判断用）
     *
     * @param itemId 拍品ID
     * @return 订单，不存在返回 null
     */
    Order findByItemId(Long itemId);

    /**
     * 查询买家的订单列表（按 ID 倒序）
     *
     * @param buyerId 买家用户ID
     * @return 订单列表
     */
    List<Order> listByBuyer(Long buyerId);
}
