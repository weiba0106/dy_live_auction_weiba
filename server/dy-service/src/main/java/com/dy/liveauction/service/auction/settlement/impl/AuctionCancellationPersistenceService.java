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

    private final AuctionItemMapper auctionItemMapper;
    private final DepositSettlementService depositSettlementService;

    @Transactional
    public void persist(
            Long itemId, String reason, RedisAuctionSnapshot redisSnapshot) {
        AuctionItem item = auctionItemMapper.selectByIdForUpdate(itemId);
        if (item == null) {
            throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        }
        if (item.getStatus() != null
                && item.getStatus() == AuctionStatus.CANCELLED.getCode()) {
            return;
        }
        if (item.getStatus() == null
                || (item.getStatus() != AuctionStatus.PENDING.getCode()
                && item.getStatus() != AuctionStatus.ACTIVE.getCode())) {
            throw new BizException(409, "Auction is already terminal");
        }
        if (item.getStatus() == AuctionStatus.ACTIVE.getCode()) {
            if (redisSnapshot == null
                    || redisSnapshot.status() == null
                    || redisSnapshot.status() != AuctionStatus.CANCELLED.getCode()) {
                throw new BizException(409, "Live auction was not cancelled in Redis");
            }
            item.setCurrentPrice(redisSnapshot.currentPrice());
            item.setCurrentBidderId(redisSnapshot.currentBidderId());
            item.setBidCount(redisSnapshot.bidCount());
            item.setActualEndTime(redisSnapshot.actualEndTime());
            item.setRedisVersion(redisSnapshot.version());
        }
        item.setStatus(AuctionStatus.CANCELLED.getCode());
        item.setWinnerId(null);
        item.setCancelReason(reason);
        auctionItemMapper.updateById(item);
        depositSettlementService.releaseAll(itemId, "AUCTION_CANCELLED");
    }
}
