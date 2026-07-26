package com.dy.liveauction.service.auction.scheduler;

import com.dy.liveauction.service.auction.AuctionService;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuctionSchedulerTest {

    private final RedisBidAdjudicator adjudicator = mock(RedisBidAdjudicator.class);
    private final AuctionService auctionService = mock(AuctionService.class);
    private final AuctionScheduler scheduler = new AuctionScheduler(adjudicator, auctionService);

    @Test
    void delayedSnapshotWithFutureEndTimeIsNotEndedFromAnOldDueMember() {
        when(adjudicator.getDueAuctionIds(any(LocalDateTime.class))).thenReturn(List.of(7L));
        when(adjudicator.getSnapshot(7L)).thenReturn(snapshot(
                2, LocalDateTime.now().plusMinutes(5)));

        scheduler.scanEndingAuctions();

        verify(auctionService, never()).endAuction(7L);
    }

    @Test
    void activeSnapshotIsEndedOnlyAfterItsRedisEndTimeIsDue() {
        when(adjudicator.getDueAuctionIds(any(LocalDateTime.class))).thenReturn(List.of(7L));
        when(adjudicator.getSnapshot(7L)).thenReturn(snapshot(
                2, LocalDateTime.now().minusSeconds(1)));

        scheduler.scanEndingAuctions();

        verify(auctionService).endAuction(7L);
    }

    @Test
    void missingAndNonActiveSnapshotsAreRemovedFromTheEndSchedule() {
        when(adjudicator.getDueAuctionIds(any(LocalDateTime.class))).thenReturn(List.of(7L, 8L));
        when(adjudicator.getSnapshot(7L)).thenReturn(null);
        when(adjudicator.getSnapshot(8L)).thenReturn(snapshot(
                4, LocalDateTime.now().minusSeconds(1)));

        scheduler.scanEndingAuctions();

        verify(adjudicator).removeEndSchedule(7L);
        verify(adjudicator).removeEndSchedule(8L);
        verify(auctionService, never()).endAuction(any());
    }

    private RedisAuctionSnapshot snapshot(Integer status, LocalDateTime endTime) {
        return new RedisAuctionSnapshot(
                new BigDecimal("850.00"), 9L, 3, endTime, status, 4L);
    }
}
