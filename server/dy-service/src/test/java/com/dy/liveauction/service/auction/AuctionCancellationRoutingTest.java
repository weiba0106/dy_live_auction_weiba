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
                mock(CacheService.class),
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
        when(items.selectById(7L)).thenReturn(active);
        when(redis.cancelIfOpen(7L)).thenReturn(cancelled);

        service.cancelAuction(7L, "merchant cancelled");

        InOrder order = inOrder(redis, persistence);
        order.verify(redis).cancelIfOpen(7L);
        order.verify(persistence).persist(7L, "merchant cancelled", cancelled);
    }

    @Test
    void activeCancellationLosingTheRedisRaceDoesNotCancelMysqlOrReleaseFunds() {
        when(items.selectById(7L)).thenReturn(item(AuctionStatus.ACTIVE));
        when(redis.cancelIfOpen(7L)).thenReturn(new RedisAuctionSnapshot(
                new BigDecimal("900.00"), 9L, 5, LocalDateTime.now(),
                AuctionStatus.SOLD.getCode(), 6L));

        assertThatThrownBy(() -> service.cancelAuction(7L, "merchant cancelled"))
                .isInstanceOf(BizException.class);

        verify(persistence, never()).persist(any(), any(), any());
    }

    @Test
    void pendingCancellationAlsoClosesRedisBeforeMysqlPersistence() {
        when(items.selectById(7L)).thenReturn(item(AuctionStatus.PENDING));
        RedisAuctionSnapshot cancelled = new RedisAuctionSnapshot(
                new BigDecimal("800.00"), null, 0, null,
                AuctionStatus.CANCELLED.getCode(), 0L);
        when(redis.cancelIfOpen(7L)).thenReturn(cancelled);

        service.cancelAuction(7L, "merchant cancelled");

        InOrder order = inOrder(redis, persistence);
        order.verify(redis).cancelIfOpen(7L);
        order.verify(persistence).persist(
                7L, "merchant cancelled", cancelled);
    }

    @Test
    void repeatedCancellationReturnsWithoutRedisOrMysqlSideEffects() {
        when(items.selectById(7L)).thenReturn(item(AuctionStatus.CANCELLED));

        service.cancelAuction(7L, "merchant cancelled");

        verify(redis, never()).cancelIfOpen(7L);
        verify(persistence, never()).persist(any(), any(), any());
    }

    @Test
    void mysqlFailureAfterRedisCancellationRetriesFromTheCompleteTerminalSnapshot() {
        AuctionItem pending = item(AuctionStatus.PENDING);
        RedisAuctionSnapshot cancelled = new RedisAuctionSnapshot(
                new BigDecimal("800.00"), null, 0, null,
                AuctionStatus.CANCELLED.getCode(), 0L);
        when(items.selectById(7L)).thenReturn(pending);
        when(redis.cancelIfOpen(7L)).thenReturn(cancelled);
        doThrow(new IllegalStateException("mysql unavailable"))
                .doNothing()
                .when(persistence).persist(
                        7L, "merchant cancelled", cancelled);

        assertThatThrownBy(() ->
                service.cancelAuction(7L, "merchant cancelled"))
                .isInstanceOf(IllegalStateException.class);
        service.cancelAuction(7L, "merchant cancelled");

        verify(redis, times(2)).cancelIfOpen(7L);
        verify(persistence, times(2)).persist(
                7L, "merchant cancelled", cancelled);
    }

    private AuctionItem item(AuctionStatus status) {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setRoomId(5L);
        item.setStatus(status.getCode());
        return item;
    }
}
