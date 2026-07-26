package com.dy.liveauction.service.auction.scheduler;

import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

@Slf4j
@Component
@RequiredArgsConstructor
public class AuctionScheduler {

    private final RedisBidAdjudicator redisBidAdjudicator;
    private final AuctionSettlementService settlementService;
    private final AuctionItemMapper auctionItemMapper;

    @Scheduled(fixedRate = 1000)
    public void scanEndingAuctions() {
        LocalDateTime now = LocalDateTime.now();
        for (Long itemId : redisBidAdjudicator.getDueAuctionIds(now)) {
            try {
                settlementService.settleDueAuction(itemId, now);
                log.info("Redis due auction settlement attempted: itemId={}", itemId);
            } catch (Exception e) {
                log.error("Auction settlement failed: itemId={}", itemId, e);
            }
        }
    }

    @Scheduled(fixedDelayString = "${auction.settlement.recovery-interval-ms:30000}")
    public void recoverEndingAuctions() {
        LocalDateTime now = LocalDateTime.now();
        for (Long itemId :
                auctionItemMapper.selectActiveRecoveryCandidates(now, 100)) {
            try {
                settlementService.settleDueAuction(itemId, now);
            } catch (Exception e) {
                log.error("Auction settlement recovery failed: itemId={}", itemId, e);
            }
        }
    }
}
