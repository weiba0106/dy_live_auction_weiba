package com.dy.liveauction.service.auction.impl;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.dao.mapper.LiveRoomMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auction.AuctionRuleValidator;
import com.dy.liveauction.service.auction.dto.BidResultVO;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicationResult;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService;
import com.dy.liveauction.service.auction.ws.AuctionWsBroadcaster;
import com.dy.liveauction.service.auction.ws.dto.AuctionEventMessage;
import com.dy.liveauction.service.auction.ws.dto.BidUpdateMessage;
import com.dy.liveauction.service.cache.CacheService;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class RedisBidServiceTest {

    private final AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
    private final LiveRoomMapper roomMapper = mock(LiveRoomMapper.class);
    private final UserMapper userMapper = mock(UserMapper.class);
    private final BidMapper bidMapper = mock(BidMapper.class);
    private final AuctionWsBroadcaster broadcaster = mock(AuctionWsBroadcaster.class);
    private final RedisBidAdjudicator adjudicator = mock(RedisBidAdjudicator.class);
    private AuctionServiceImpl service;

    @BeforeEach
    void setUp() {
        service = new AuctionServiceImpl(itemMapper, roomMapper, userMapper, bidMapper, broadcaster,
                mock(CacheService.class), adjudicator,
                mock(ApplicationEventPublisher.class), new AuctionRuleValidator(),
                mock(AuctionRegistrationService.class),
                mock(AuctionCancellationPersistenceService.class),
                mock(AuctionSettlementService.class));
        when(adjudicator.isEnabled()).thenReturn(true);
    }

    @Test
    void acceptedBidReturnsImmediateResultAndBroadcastsWithoutSynchronousPersistence() {
        RedisBidAdjudicationResult accepted = acceptedResult(false);
        when(adjudicator.adjudicate(eq(7L), eq(9L), eq(new BigDecimal("850.00")),
                any(LocalDateTime.class), eq("req-1"))).thenReturn(accepted);

        BidResultVO result = service.placeBid(7L, 9L, new BigDecimal("850.00"), "req-1");

        assertThat(result.getItemId()).isEqualTo(7L);
        assertThat(result.getAmount()).isEqualByComparingTo("850.00");
        assertThat(result.getBidCount()).isEqualTo(3);
        assertThat(result.getVersion()).isEqualTo(4L);
        assertThat(result.isDuplicate()).isFalse();

        ArgumentCaptor<BidUpdateMessage> messageCaptor = ArgumentCaptor.forClass(BidUpdateMessage.class);
        verify(broadcaster).broadcastBidUpdate(eq(5L), messageCaptor.capture());
        assertThat(messageCaptor.getValue().getPrice()).isEqualByComparingTo("850.00");
        assertThat(messageCaptor.getValue().getCount()).isEqualTo(3);
        assertThat(messageCaptor.getValue().getBidder()).isNull();
        assertThat(messageCaptor.getValue().getBidderId()).isEqualTo(9L);
        assertThat(messageCaptor.getValue().getSold()).isFalse();
        assertThat(messageCaptor.getValue().getStatus()).isEqualTo(2);
        assertThat(messageCaptor.getValue().getVersion()).isEqualTo(4L);
        verifyNoInteractions(itemMapper, bidMapper, userMapper);
    }

    @Test
    void soldBidBroadcastsSoldStateInBidUpdateAndAuctionEvent() {
        RedisBidAdjudicationResult sold = acceptedResult(false);
        sold.setSold(true);
        when(adjudicator.adjudicate(eq(7L), eq(9L), eq(new BigDecimal("850.00")),
                any(LocalDateTime.class), eq("req-sold"))).thenReturn(sold);

        service.placeBid(7L, 9L, new BigDecimal("850.00"), "req-sold");

        ArgumentCaptor<BidUpdateMessage> bidCaptor = ArgumentCaptor.forClass(BidUpdateMessage.class);
        verify(broadcaster).broadcastBidUpdate(eq(5L), bidCaptor.capture());
        assertThat(bidCaptor.getValue().getBidderId()).isEqualTo(9L);
        assertThat(bidCaptor.getValue().getSold()).isTrue();
        assertThat(bidCaptor.getValue().getStatus()).isEqualTo(4);
        assertThat(bidCaptor.getValue().getVersion()).isEqualTo(4L);

        ArgumentCaptor<AuctionEventMessage> eventCaptor =
                ArgumentCaptor.forClass(AuctionEventMessage.class);
        verify(broadcaster).broadcastAuctionEvent(eq(5L), eventCaptor.capture());
        assertThat(eventCaptor.getValue().getEvent()).isEqualTo("SOLD");
        assertThat(eventCaptor.getValue().getItemId()).isEqualTo(7L);
        assertThat(eventCaptor.getValue().getStatus()).isEqualTo(4);
        assertThat(eventCaptor.getValue().getVersion()).isEqualTo(4L);
        assertThat(eventCaptor.getValue().getFinalPrice()).isEqualByComparingTo("850.00");
    }

    @Test
    void duplicateReturnsSameResultWithoutBroadcastingAgain() {
        RedisBidAdjudicationResult duplicate = acceptedResult(true);
        when(adjudicator.adjudicate(eq(7L), eq(9L), eq(new BigDecimal("850.00")),
                any(LocalDateTime.class), eq("req-1"))).thenReturn(duplicate);

        BidResultVO result = service.placeBid(7L, 9L, new BigDecimal("850.00"), "req-1");

        assertThat(result.getAmount()).isEqualByComparingTo("850.00");
        assertThat(result.isDuplicate()).isTrue();
        verifyNoInteractions(broadcaster, itemMapper, bidMapper, userMapper);
    }

    @Test
    void redisFailureReturnsServiceUnavailableWithoutDatabaseFallback() {
        when(adjudicator.adjudicate(eq(7L), eq(9L), eq(new BigDecimal("850.00")),
                any(LocalDateTime.class), eq("req-1"))).thenThrow(new IllegalStateException("redis down"));

        assertThatThrownBy(() -> service.placeBid(7L, 9L, new BigDecimal("850.00"), "req-1"))
                .isInstanceOf(BizException.class)
                .extracting(throwable -> ((BizException) throwable).getCode())
                .isEqualTo(503);
        verifyNoInteractions(itemMapper, bidMapper, userMapper, broadcaster);
    }

    @Test
    void disabledRedisEngineReturnsServiceUnavailableWithoutAdjudication() {
        when(adjudicator.isEnabled()).thenReturn(false);

        assertThatThrownBy(() -> service.placeBid(7L, 9L, new BigDecimal("850.00"), "req-1"))
                .isInstanceOf(BizException.class)
                .extracting(throwable -> ((BizException) throwable).getCode())
                .isEqualTo(503);
        verify(adjudicator, never()).adjudicate(any(), any(), any(), any(), any());
        verifyNoInteractions(itemMapper, bidMapper, userMapper, broadcaster);
    }

    @Test
    void blankOrOversizedRequestIdIsRejectedBeforeRedis() {
        assertThatThrownBy(() -> service.placeBid(7L, 9L, new BigDecimal("850.00"), " "))
                .isInstanceOf(BizException.class)
                .extracting(throwable -> ((BizException) throwable).getCode())
                .isEqualTo(400);
        assertThatThrownBy(() -> service.placeBid(
                7L, 9L, new BigDecimal("850.00"), "x".repeat(65)))
                .isInstanceOf(BizException.class)
                .extracting(throwable -> ((BizException) throwable).getCode())
                .isEqualTo(400);
        verify(adjudicator, never()).adjudicate(any(), any(), any(), any(), any());
    }

    private RedisBidAdjudicationResult acceptedResult(boolean duplicate) {
        RedisBidAdjudicationResult result = new RedisBidAdjudicationResult();
        result.setItemId(7L);
        result.setRoomId(5L);
        result.setItemName("Camera");
        result.setUserId(9L);
        result.setAmount(new BigDecimal("850.00"));
        result.setOldPrice(new BigDecimal("800.00"));
        result.setOldBidderId(8L);
        result.setBidCount(3);
        result.setActualEndTime(LocalDateTime.of(2026, 7, 26, 20, 0));
        result.setVersion(4L);
        result.setDuplicate(duplicate);
        return result;
    }
}
