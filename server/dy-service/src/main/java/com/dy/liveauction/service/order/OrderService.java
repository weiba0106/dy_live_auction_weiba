package com.dy.liveauction.service.order;

import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.Order;

import java.time.LocalDateTime;
import java.util.List;

public interface OrderService {

    Order createSettlementOrder(
            AuctionItem item,
            AuctionRegistration winnerRegistration,
            LocalDateTime settledAt);

    Order findByItemId(Long itemId);

    Order payOrder(Long orderId, Long buyerId);

    List<Order> listByBuyer(Long buyerId);
}
