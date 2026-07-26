package com.dy.liveauction.service.auction.scheduler;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.service.auction.AuctionService;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 竞拍结束扫描 —— Redis 结束队列和实时快照是结束时间权威。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuctionScheduler {

    private final RedisBidAdjudicator redisBidAdjudicator;
    private final AuctionService auctionService;

    @Scheduled(fixedRate = 1000)
    public void scanEndingAuctions() {
        LocalDateTime now = LocalDateTime.now();
        for (Long itemId : redisBidAdjudicator.getDueAuctionIds(now)) {
            try {
                RedisAuctionSnapshot snapshot = redisBidAdjudicator.getSnapshot(itemId);
                if (snapshot == null
                        || snapshot.status() == null
                        || snapshot.status() != AuctionStatus.ACTIVE.getCode()) {
                    redisBidAdjudicator.removeEndSchedule(itemId);
                    continue;
                }
                if (snapshot.actualEndTime() == null || snapshot.actualEndTime().isAfter(now)) {
                    continue;
                }
                auctionService.endAuction(itemId);
                log.info("Redis 到期结束竞拍: itemId={}, version={}", itemId, snapshot.version());
            } catch (Exception e) {
                log.error("结束竞拍失败: itemId={}", itemId, e);
            }
        }
    }
}
