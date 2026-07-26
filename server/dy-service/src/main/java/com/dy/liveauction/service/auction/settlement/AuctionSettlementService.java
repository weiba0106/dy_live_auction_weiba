package com.dy.liveauction.service.auction.settlement;

import com.dy.liveauction.dao.entity.Order;

import java.time.LocalDateTime;

public interface AuctionSettlementService {

    Order settleDueAuction(Long itemId, LocalDateTime settledAt);
}
