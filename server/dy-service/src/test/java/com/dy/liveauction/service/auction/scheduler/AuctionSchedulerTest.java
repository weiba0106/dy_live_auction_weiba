package com.dy.liveauction.service.auction.scheduler;

import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuctionSchedulerTest {

    private final RedisBidAdjudicator adjudicator = mock(RedisBidAdjudicator.class);
    private final AuctionSettlementService settlement = mock(AuctionSettlementService.class);
    private final AuctionItemMapper items = mock(AuctionItemMapper.class);
    private final AuctionScheduler scheduler =
            new AuctionScheduler(adjudicator, settlement, items);

    @Test
    void dueIdsGoStraightToAtomicSettlementWithoutPreRemovingTheirSchedule() {
        when(adjudicator.getDueAuctionIds(any(LocalDateTime.class)))
                .thenReturn(List.of(7L));

        scheduler.scanEndingAuctions();

        verify(settlement).settleDueAuction(eq(7L), any(LocalDateTime.class));
        verify(adjudicator, never()).removeEndSchedule(7L);
        verify(adjudicator, never()).getSnapshot(7L);
    }

    @Test
    void oneFailedDueSettlementDoesNotPreventOtherDueIdsFromBeingTried() {
        when(adjudicator.getDueAuctionIds(any(LocalDateTime.class)))
                .thenReturn(List.of(7L, 8L));
        when(settlement.settleDueAuction(eq(7L), any(LocalDateTime.class)))
                .thenThrow(new IllegalStateException("mysql unavailable"));

        scheduler.scanEndingAuctions();

        verify(settlement).settleDueAuction(eq(8L), any(LocalDateTime.class));
    }

    @Test
    void mysqlRecoveryCandidatesUseTheSameAtomicRedisSettlementPath() {
        when(items.selectActiveRecoveryCandidates(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(7L, 8L));

        scheduler.recoverEndingAuctions();

        verify(settlement).settleDueAuction(eq(7L), any(LocalDateTime.class));
        verify(settlement).settleDueAuction(eq(8L), any(LocalDateTime.class));
        verify(adjudicator, never()).removeEndSchedule(any());
    }
}
