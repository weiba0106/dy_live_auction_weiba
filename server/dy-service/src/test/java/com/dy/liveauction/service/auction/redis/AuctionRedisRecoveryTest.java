package com.dy.liveauction.service.auction.redis;

import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuctionRedisRecoveryTest {

    private final AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
    private final AuctionRegistrationService registrations =
            mock(AuctionRegistrationService.class);
    private final RedisBidAdjudicator redis = mock(RedisBidAdjudicator.class);
    private final AuctionRedisRecovery recovery = new AuctionRedisRecovery(
            itemMapper, registrations, redis, "auction-bid-persistence");

    @Test
    void restoresMissingOpenStateWithFrozenRegistrantsAndReportsBacklog() {
        AuctionItem active = activeItem(7L);
        when(itemMapper.selectOpenAuctions()).thenReturn(List.of(active));
        when(redis.hasState(7L)).thenReturn(false);
        when(registrations.listFrozenUserIds(7L)).thenReturn(List.of(9L, 10L));
        when(redis.initializeAuctionIfMissing(active, List.of(9L, 10L)))
                .thenReturn(true);
        when(redis.getBacklog("auction-bid-persistence"))
                .thenReturn(new RedisBidAdjudicator.Backlog(3L, 2L));

        AuctionRedisRecovery.RecoverySummary summary = recovery.recover();

        assertThat(summary).isEqualTo(
                new AuctionRedisRecovery.RecoverySummary(1, 2, 0, 3L, 2L));
        verify(redis).initializeAuctionIfMissing(active, List.of(9L, 10L));
    }

    @Test
    void doesNotOverwriteExistingLiveStateOrLoadItsRegistrants() {
        AuctionItem active = activeItem(7L);
        when(itemMapper.selectOpenAuctions()).thenReturn(List.of(active));
        when(redis.hasState(7L)).thenReturn(true);
        when(redis.getBacklog("auction-bid-persistence"))
                .thenReturn(new RedisBidAdjudicator.Backlog(0L, 0L));

        AuctionRedisRecovery.RecoverySummary summary = recovery.recover();

        assertThat(summary.recoveredItems()).isZero();
        assertThat(summary.recoveredRegistrations()).isZero();
        verify(registrations, never()).listFrozenUserIds(7L);
        verify(redis, never()).initializeAuctionIfMissing(any(), any());
    }

    @Test
    void terminalStateWinningTheInitializationRaceIsNotCountedAsRecovered() {
        AuctionItem active = activeItem(7L);
        when(itemMapper.selectOpenAuctions()).thenReturn(List.of(active));
        when(redis.hasState(7L)).thenReturn(false);
        when(registrations.listFrozenUserIds(7L)).thenReturn(List.of(9L));
        when(redis.initializeAuctionIfMissing(active, List.of(9L)))
                .thenReturn(false);
        when(redis.getBacklog("auction-bid-persistence"))
                .thenReturn(new RedisBidAdjudicator.Backlog(0L, 0L));

        AuctionRedisRecovery.RecoverySummary summary = recovery.recover();

        assertThat(summary.recoveredItems()).isZero();
        assertThat(summary.recoveredRegistrations()).isZero();
        assertThat(summary.failedItems()).isZero();
    }

    @Test
    void oneItemFailureDoesNotPreventRecoveryOfTheNextOpenItem() {
        AuctionItem failing = activeItem(7L);
        AuctionItem healthy = activeItem(8L);
        when(itemMapper.selectOpenAuctions())
                .thenReturn(List.of(failing, healthy));
        when(redis.hasState(7L))
                .thenThrow(new IllegalStateException("redis timeout"));
        when(redis.hasState(8L)).thenReturn(false);
        when(registrations.listFrozenUserIds(8L)).thenReturn(List.of(10L));
        when(redis.initializeAuctionIfMissing(healthy, List.of(10L)))
                .thenReturn(true);
        when(redis.getBacklog("auction-bid-persistence"))
                .thenReturn(new RedisBidAdjudicator.Backlog(0L, 0L));

        AuctionRedisRecovery.RecoverySummary summary = recovery.recover();

        assertThat(summary).isEqualTo(
                new AuctionRedisRecovery.RecoverySummary(1, 1, 1, 0L, 0L));
        verify(redis).initializeAuctionIfMissing(healthy, List.of(10L));
    }

    @Test
    void backlogInspectionFailurePreservesTheSuccessfulRecoverySummary() {
        AuctionItem active = activeItem(7L);
        when(itemMapper.selectOpenAuctions()).thenReturn(List.of(active));
        when(redis.hasState(7L)).thenReturn(false);
        when(registrations.listFrozenUserIds(7L)).thenReturn(List.of(9L));
        when(redis.initializeAuctionIfMissing(active, List.of(9L)))
                .thenReturn(true);
        when(redis.getBacklog("auction-bid-persistence"))
                .thenThrow(new IllegalStateException("group unavailable"));

        AuctionRedisRecovery.RecoverySummary summary = recovery.recover();

        assertThat(summary).isEqualTo(
                new AuctionRedisRecovery.RecoverySummary(1, 1, 0, -1L, -1L));
    }

    private AuctionItem activeItem(Long id) {
        AuctionItem item = new AuctionItem();
        item.setId(id);
        item.setRoomId(5L);
        item.setName("Camera");
        item.setStatus(2);
        item.setStartPrice(new BigDecimal("800.00"));
        item.setCurrentPrice(new BigDecimal("800.00"));
        item.setIncrementAmount(new BigDecimal("50.00"));
        item.setDelaySeconds(10);
        return item;
    }
}
