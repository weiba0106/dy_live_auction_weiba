package com.dy.liveauction.service.auction.scheduler;

import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 竞拍到期调度器 — 双路径关拍/结算驱动
 *
 * 主路径：每秒扫 Redis 到期时间表（endZSet），到期即结算（毫秒级精度）
 * 兜底路径：定期扫 MySQL 中 ACTIVE 且已过期的候选（防 Redis 丢事件/
 *           调度遗漏），同一拍品两路径可能重复触发，由结算服务 CAS 幂等保护
 * 单拍品结算异常不影响其他拍品（fail-soft）
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AuctionScheduler {

    private final RedisBidAdjudicator redisBidAdjudicator;
    private final AuctionSettlementService settlementService;
    private final AuctionItemMapper auctionItemMapper;

    /**
     * 主路径：每秒扫描 Redis 到期时间表，逐个触发结算
     * （closeIfDue 在结算服务内原子关拍，重复触发安全）
     */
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

    /**
     * 兜底路径：定期扫描 MySQL 中已过期但仍是 ACTIVE 的拍品，逐个结算
     * （覆盖 Redis 事件丢失/服务重启期间的遗漏，最多 100 条/轮）
     */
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
