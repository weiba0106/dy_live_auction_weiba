package com.dy.liveauction.service.auction;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.LiveRoom;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.dao.mapper.LiveRoomMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auction.impl.AuctionServiceImpl;
import com.dy.liveauction.service.auction.dto.AuctionCreateRequest;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService;
import com.dy.liveauction.service.auction.ws.AuctionWsBroadcaster;
import com.dy.liveauction.service.cache.CacheService;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuctionStartAfterCommitTest {

    private final AuctionItemMapper items = mock(AuctionItemMapper.class);
    private final LiveRoomMapper rooms = mock(LiveRoomMapper.class);
    private final AuctionRegistrationService registrations =
            mock(AuctionRegistrationService.class);
    private final RedisBidAdjudicator redis = mock(RedisBidAdjudicator.class);
    private final AuctionServiceImpl service = new AuctionServiceImpl(
            items,
            rooms,
            mock(UserMapper.class),
            mock(BidMapper.class),
            mock(AuctionWsBroadcaster.class),
            mock(CacheService.class),
            redis,
            mock(ApplicationEventPublisher.class),
            new AuctionRuleValidator(),
            registrations,
            mock(AuctionCancellationPersistenceService.class),
            mock(AuctionSettlementService.class));

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void delayedStartCallbackSkipsRedisInitializationWhenMysqlIsAlreadyCancelled() {
        AuctionItem pending = item(AuctionStatus.PENDING);
        AuctionItem cancelled = item(AuctionStatus.CANCELLED);
        when(items.selectByIdForUpdate(7L)).thenReturn(pending);
        when(items.selectById(7L)).thenReturn(cancelled);
        when(items.startIfPending(anyLong(), any(), any(), any())).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();

        service.startAuction(7L, 3L);
        runAfterCommitCallbacks();

        verify(registrations, never()).listFrozenUserIds(anyLong());
        verify(redis, never()).initializeAuction(any(), any());
    }

    @Test
    void delayedStartCallbackLoadsRegistrantsAndInitializesWhenMysqlRemainsActive() {
        AuctionItem pending = item(AuctionStatus.PENDING);
        AuctionItem active = item(AuctionStatus.ACTIVE);
        when(items.selectByIdForUpdate(7L)).thenReturn(pending);
        when(items.selectById(7L)).thenReturn(active);
        when(items.startIfPending(anyLong(), any(), any(), any())).thenReturn(1);
        when(registrations.listFrozenUserIds(7L)).thenReturn(List.of(9L, 10L));
        TransactionSynchronizationManager.initSynchronization();

        service.startAuction(7L, 3L);

        verify(registrations, never()).listFrozenUserIds(anyLong());
        runAfterCommitCallbacks();
        verify(redis).initializeAuction(active, List.of(9L, 10L));
    }

    @Test
    void nonOwnerCannotStartOrScheduleRedisInitialization() {
        when(items.selectByIdForUpdate(7L)).thenReturn(item(AuctionStatus.PENDING));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.startAuction(7L, 99L))
                .isInstanceOf(com.dy.liveauction.common.exception.BizException.class)
                .extracting(error -> ((com.dy.liveauction.common.exception.BizException) error).getCode())
                .isEqualTo(403);

        verify(items, never()).startIfPending(anyLong(), any(), any(), any());
        verify(redis, never()).initializeAuction(any(), any());
    }

    @Test
    void delayedCreateCallbackSkipsPendingPreheatWhenMysqlIsAlreadyCancelled() {
        LiveRoom room = new LiveRoom();
        room.setId(5L);
        room.setMerchantId(3L);
        room.setStatus(2);
        when(rooms.selectById(5L)).thenReturn(room);
        doAnswer(invocation -> {
            AuctionItem inserted = invocation.getArgument(0);
            inserted.setId(7L);
            return 1;
        }).when(items).insert(any(AuctionItem.class));
        when(items.selectById(7L)).thenReturn(item(AuctionStatus.CANCELLED));
        TransactionSynchronizationManager.initSynchronization();

        service.createAuction(3L, createRequest());
        runAfterCommitCallbacks();

        verify(redis, never()).initializeAuction(any(), any());
    }

    private void runAfterCommitCallbacks() {
        for (TransactionSynchronization synchronization
                : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }
    }

    private AuctionItem item(AuctionStatus status) {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setRoomId(5L);
        item.setMerchantId(3L);
        item.setName("Camera");
        item.setStatus(status.getCode());
        item.setDurationMinutes(5);
        item.setStartPrice(new BigDecimal("800.00"));
        item.setCurrentPrice(new BigDecimal("800.00"));
        item.setIncrementAmount(new BigDecimal("50.00"));
        item.setDelaySeconds(10);
        return item;
    }

    private AuctionCreateRequest createRequest() {
        AuctionCreateRequest request = new AuctionCreateRequest();
        request.setRoomId(5L);
        request.setName("Camera");
        request.setStartPrice(new BigDecimal("800.00"));
        request.setIncrementAmount(new BigDecimal("50.00"));
        request.setDurationMinutes(5);
        request.setDelaySeconds(10);
        return request;
    }
}
