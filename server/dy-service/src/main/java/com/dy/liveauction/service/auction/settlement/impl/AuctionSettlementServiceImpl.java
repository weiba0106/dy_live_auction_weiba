package com.dy.liveauction.service.auction.settlement.impl;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.AuctionRegistrationMapper;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import com.dy.liveauction.service.fund.DepositSettlementService;
import com.dy.liveauction.service.order.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

@Service
@RequiredArgsConstructor
public class AuctionSettlementServiceImpl implements AuctionSettlementService {

    private final RedisBidAdjudicator redisBidAdjudicator;
    private final AuctionItemMapper auctionItemMapper;
    private final AuctionRegistrationMapper registrationMapper;
    private final DepositSettlementService depositSettlementService;
    private final OrderService orderService;

    @Override
    @Transactional
    public Order settleDueAuction(Long itemId, LocalDateTime settledAt) {
        RedisAuctionSnapshot snapshot = redisBidAdjudicator.closeIfDue(
                itemId, settledAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
        if (snapshot == null) {
            return null;
        }
        if (!isSettlementStatus(snapshot.status())) {
            return null;
        }

        AuctionItem item = auctionItemMapper.selectByIdForUpdate(itemId);
        if (item == null) {
            throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        }
        if (isTerminal(item.getStatus())) {
            if (item.getStatus().equals(snapshot.status())) {
                return item.getStatus() == AuctionStatus.SOLD.getCode()
                        ? orderService.findByItemId(itemId) : null;
            }
            throw new BizException(409, "Auction reached a different terminal status");
        }

        List<AuctionRegistration> frozen =
                registrationMapper.selectFrozenByItem(itemId);
        AuctionRegistration winner = null;
        if (snapshot.status() == AuctionStatus.SOLD.getCode()) {
            winner = requireWinner(snapshot, frozen);
        }

        if (snapshot.version() == null) {
            throw new BizException(500, "Missing Redis settlement version");
        }
        int updated = auctionItemMapper.finalizeOpenFromSnapshot(
                itemId,
                snapshot.status(),
                snapshot.status() == AuctionStatus.SOLD.getCode()
                        ? snapshot.currentBidderId() : null,
                snapshot.currentPrice(),
                snapshot.currentBidderId(),
                snapshot.bidCount(),
                snapshot.actualEndTime(),
                snapshot.version());
        if (updated != 1) {
            throw new BizException(409, "Auction final snapshot was not persisted");
        }
        applyFinalSnapshot(item, snapshot);

        if (snapshot.status() == AuctionStatus.ENDED.getCode()) {
            depositSettlementService.releaseAll(itemId, "AUCTION_UNSOLD");
            return null;
        }
        depositSettlementService.releaseLosers(
                itemId, snapshot.currentBidderId(), "AUCTION_LOST");
        return orderService.createSettlementOrder(item, winner, settledAt);
    }

    private AuctionRegistration requireWinner(
            RedisAuctionSnapshot snapshot,
            List<AuctionRegistration> frozen) {
        if (snapshot.currentBidderId() == null
                || snapshot.currentPrice() == null
                || snapshot.currentPrice().scale() > 2
                || snapshot.currentPrice().signum() < 0) {
            throw new BizException(500, "Invalid winner snapshot");
        }
        AuctionRegistration winner = frozen.stream()
                .filter(registration -> snapshot.currentBidderId()
                        .equals(registration.getUserId()))
                .filter(registration -> registration.getStatus() != null
                        && registration.getStatus()
                        == RegistrationStatus.FROZEN.getCode())
                .findFirst()
                .orElseThrow(() -> new BizException(
                        500, "Frozen winner registration not found"));
        BigDecimal deposit = winner.getDepositAmount();
        if (deposit == null
                || deposit.scale() > 2
                || deposit.signum() < 0
                || deposit.compareTo(snapshot.currentPrice()) > 0) {
            throw new BizException(500, "Invalid winner deposit amount");
        }
        return winner;
    }

    private void applyFinalSnapshot(
            AuctionItem item, RedisAuctionSnapshot snapshot) {
        item.setCurrentPrice(snapshot.currentPrice());
        item.setCurrentBidderId(snapshot.currentBidderId());
        item.setBidCount(snapshot.bidCount());
        item.setActualEndTime(snapshot.actualEndTime());
        item.setRedisVersion(snapshot.version());
        item.setStatus(snapshot.status());
        item.setWinnerId(snapshot.status() == AuctionStatus.SOLD.getCode()
                ? snapshot.currentBidderId() : null);
    }

    private boolean isSettlementStatus(Integer status) {
        return status != null && (status == AuctionStatus.ENDED.getCode()
                || status == AuctionStatus.SOLD.getCode());
    }

    private boolean isTerminal(Integer status) {
        return status != null && (status == AuctionStatus.ENDED.getCode()
                || status == AuctionStatus.SOLD.getCode()
                || status == AuctionStatus.CANCELLED.getCode());
    }
}
