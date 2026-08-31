package com.dy.liveauction.service.auction;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.dao.mapper.LiveRoomMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auction.impl.AuctionServiceImpl;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService.PendingCancellationResult;
import com.dy.liveauction.service.auction.ws.AuctionWsBroadcaster;
import com.dy.liveauction.service.cache.CacheService;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuctionCancellationRoutingTest {

    private final AuctionItemMapper items = mock(AuctionItemMapper.class);
    private final RedisBidAdjudicator redis = mock(RedisBidAdjudicator.class);
    private final CacheService cache = mock(CacheService.class);
    private final AuctionCancellationPersistenceService persistence =
            mock(AuctionCancellationPersistenceService.class);
    private AuctionServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AuctionServiceImpl(
                items,
                mock(LiveRoomMapper.class),
                mock(UserMapper.class),
                mock(BidMapper.class),
                mock(AuctionWsBroadcaster.class),
                cache,
                redis,
                mock(ApplicationEventPublisher.class),
                new AuctionRuleValidator(),
                mock(AuctionRegistrationService.class),
                persistence,
                mock(AuctionSettlementService.class));
    }

    @Test
    void activeCancellationClosesRedisBeforeStartingMysqlPersistence() {
        AuctionItem active = item(AuctionStatus.ACTIVE);
        RedisAuctionSnapshot cancelled = new RedisAuctionSnapshot(
                new BigDecimal("900.00"), 9L, 5, LocalDateTime.now(),
                AuctionStatus.CANCELLED.getCode(), 6L);
        when(persistence.cancelPendingIfPending(7L, 3L, "merchant cancelled"))
                .thenReturn(PendingCancellationResult.ACTIVE);
        when(items.selectById(7L)).thenReturn(active);
        when(redis.cancelIfOpen(7L)).thenReturn(cancelled);

        service.cancelAuction(7L, 3L, "merchant cancelled");

        InOrder order = inOrder(persistence, redis);
        order.verify(persistence).cancelPendingIfPending(7L, 3L, "merchant cancelled");
        order.verify(redis).cancelIfOpen(7L);
        order.verify(persistence).persistActiveCancellation(
                7L, 3L, "merchant cancelled", cancelled);
    }

    @Test
    void activeCancellationLosingTheRedisRaceDoesNotCancelMysqlOrReleaseFunds() {
        when(persistence.cancelPendingIfPending(7L, 3L, "merchant cancelled"))
                .thenReturn(PendingCancellationResult.ACTIVE);
        when(redis.cancelIfOpen(7L)).thenReturn(new RedisAuctionSnapshot(
                new BigDecimal("900.00"), 9L, 5, LocalDateTime.now(),
                AuctionStatus.SOLD.getCode(), 6L));

        assertThatThrownBy(() -> service.cancelAuction(7L, 3L, "merchant cancelled"))
                .isInstanceOf(BizException.class);

        verify(persistence, never()).persistActiveCancellation(any(), any(), any(), any());
    }

    @Test
    void pendingCancellationSucceedsWhenBestEffortRedisCleanupIsDown() {
        when(persistence.cancelPendingIfPending(7L, 3L, "merchant cancelled"))
                .thenReturn(PendingCancellationResult.CANCELLED);
        when(items.selectById(7L)).thenReturn(item(AuctionStatus.CANCELLED));
        when(redis.cancelIfOpen(7L))
                .thenThrow(new IllegalStateException("redis unavailable"));

        service.cancelAuction(7L, 3L, "merchant cancelled");

        verify(persistence).cancelPendingIfPending(7L, 3L, "merchant cancelled");
        verify(redis).cancelIfOpen(7L);
        verify(persistence, never()).persistActiveCancellation(any(), any(), any(), any());
    }

    @Test
    void pendingCancellationRemainsSuccessfulWhenRedisBackedCacheIsDown() {
        when(persistence.cancelPendingIfPending(7L, 3L, "merchant cancelled"))
                .thenReturn(PendingCancellationResult.CANCELLED);
        when(items.selectById(7L)).thenReturn(item(AuctionStatus.CANCELLED));
        doThrow(new IllegalStateException("redis cache unavailable"))
                .when(cache).invalidate(any());

        service.cancelAuction(7L, 3L, "merchant cancelled");

        verify(persistence).cancelPendingIfPending(7L, 3L, "merchant cancelled");
    }

    @Test
    void repeatedCancellationReturnsWithoutRedisOrMysqlSideEffects() {
        when(persistence.cancelPendingIfPending(7L, 3L, "merchant cancelled"))
                .thenReturn(PendingCancellationResult.TERMINAL);

        service.cancelAuction(7L, 3L, "merchant cancelled");

        verify(redis, never()).cancelIfOpen(7L);
        verify(persistence, never()).persistActiveCancellation(any(), any(), any(), any());
    }

    @Test
    void mysqlFailureAfterRedisCancellationRetriesFromTheCompleteTerminalSnapshot() {
        AuctionItem active = item(AuctionStatus.ACTIVE);
        RedisAuctionSnapshot cancelled = new RedisAuctionSnapshot(
                new BigDecimal("800.00"), null, 0, null,
                AuctionStatus.CANCELLED.getCode(), 0L);
        when(persistence.cancelPendingIfPending(7L, 3L, "merchant cancelled"))
                .thenReturn(PendingCancellationResult.ACTIVE);
        when(items.selectById(7L)).thenReturn(active);
        when(redis.cancelIfOpen(7L)).thenReturn(cancelled);
        doThrow(new IllegalStateException("mysql unavailable"))
                .doNothing()
                .when(persistence).persistActiveCancellation(
                        7L, 3L, "merchant cancelled", cancelled);

        assertThatThrownBy(() ->
                service.cancelAuction(7L, 3L, "merchant cancelled"))
                .isInstanceOf(IllegalStateException.class);
        service.cancelAuction(7L, 3L, "merchant cancelled");

        verify(redis, times(2)).cancelIfOpen(7L);
        verify(persistence, times(2)).persistActiveCancellation(
                7L, 3L, "merchant cancelled", cancelled);
    }

    private AuctionItem item(AuctionStatus status) {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setRoomId(5L);
        item.setMerchantId(3L);
        item.setStatus(status.getCode());
        return item;
    }
}
