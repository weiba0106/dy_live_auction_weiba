package com.dy.liveauction.service.auction.settlement.impl;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.fund.DepositSettlementService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AuctionCancellationPersistenceService {

    public enum PendingCancellationResult {
        CANCELLED,
        ACTIVE,
        TERMINAL
    }

    private final AuctionItemMapper auctionItemMapper;
    private final DepositSettlementService depositSettlementService;

    @Transactional
    public PendingCancellationResult cancelPendingIfPending(
            Long itemId, Long merchantId, String reason) {
        AuctionItem item = auctionItemMapper.selectByIdForUpdate(itemId);
        if (item == null) {
            throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        }
        requireOwner(item, merchantId);
        if (item.getStatus() != null && item.getStatus() == AuctionStatus.PENDING.getCode()) {
            int updated = auctionItemMapper.cancelPendingIfPending(itemId, reason);
            if (updated != 1) {
                throw new BizException(409, "Auction status changed while cancelling");
            }
            depositSettlementService.releaseAll(itemId, "AUCTION_CANCELLED");
            return PendingCancellationResult.CANCELLED;
        }
        if (item.getStatus() != null && item.getStatus() == AuctionStatus.ACTIVE.getCode()) {
            return PendingCancellationResult.ACTIVE;
        }
        if (isTerminal(item.getStatus())) {
            return PendingCancellationResult.TERMINAL;
        }
        throw new BizException(409, "Auction has an invalid status");
    }

    @Transactional
    public void persistActiveCancellation(
            Long itemId, Long merchantId, String reason,
            RedisAuctionSnapshot redisSnapshot) {
        AuctionItem item = auctionItemMapper.selectByIdForUpdate(itemId);
        if (item == null) {
            throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        }
        requireOwner(item, merchantId);
        if (item.getStatus() != null
                && item.getStatus() == AuctionStatus.CANCELLED.getCode()) {
            return;
        }
        if (isTerminal(item.getStatus())) {
            throw new BizException(409, "Auction reached a different terminal status");
        }
        if (item.getStatus() == null
                || item.getStatus() != AuctionStatus.ACTIVE.getCode()) {
            throw new BizException(409, "Auction is no longer active");
        }
        if (redisSnapshot == null
                || redisSnapshot.status() == null
                || redisSnapshot.status() != AuctionStatus.CANCELLED.getCode()
                || redisSnapshot.version() == null) {
            throw new BizException(409, "Live auction was not cancelled in Redis");
        }
        int updated = auctionItemMapper.cancelOpenFromSnapshot(
                itemId,
                reason,
                redisSnapshot.currentPrice(),
                redisSnapshot.currentBidderId(),
                redisSnapshot.bidCount(),
                redisSnapshot.actualEndTime(),
                redisSnapshot.version());
        if (updated != 1) {
            throw new BizException(409, "Auction final snapshot was not persisted");
        }
        depositSettlementService.releaseAll(itemId, "AUCTION_CANCELLED");
    }

    private boolean isTerminal(Integer status) {
        return status != null && (status == AuctionStatus.ENDED.getCode()
                || status == AuctionStatus.SOLD.getCode()
                || status == AuctionStatus.CANCELLED.getCode());
    }

    private void requireOwner(AuctionItem item, Long merchantId) {
        if (merchantId == null || !merchantId.equals(item.getMerchantId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
    }
}
