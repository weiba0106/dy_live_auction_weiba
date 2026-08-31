package com.dy.liveauction.service.auction.stream;

import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.Bid;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.BidMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BidPersistenceServiceTest {

    private final AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
    private final BidMapper bidMapper = mock(BidMapper.class);
    private BidPersistenceService service;

    @BeforeEach
    void setUp() {
        service = new BidPersistenceService(itemMapper, bidMapper);
    }

    @Test
    void acceptedEventPersistsEveryBidFieldAndAdvancesANewerActiveSnapshot() {
        AuctionItem item = item(2, 2L, 8L, null);
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(item);
        when(bidMapper.existsByItemAndRequestId(7L, "req-1")).thenReturn(false);
        when(itemMapper.updateSnapshotIfNewer(
                eq(7L), eq(3L), eq(new BigDecimal("850.25")), eq(9L), eq(4),
                eq(LocalDateTime.of(2026, 7, 26, 20, 0)))).thenReturn(1);
        when(bidMapper.markValidByItemAndRequestId(7L, "req-1")).thenReturn(1);

        service.persist(event("req-1", 3L, 9L));

        ArgumentCaptor<Bid> bidCaptor = ArgumentCaptor.forClass(Bid.class);
        verify(bidMapper).insert(bidCaptor.capture());
        Bid bid = bidCaptor.getValue();
        assertThat(bid.getRequestId()).isEqualTo("req-1");
        assertThat(bid.getRedisVersion()).isEqualTo(3L);
        assertThat(bid.getBidTime()).isEqualTo(LocalDateTime.of(2026, 7, 26, 19, 59, 58));
        assertThat(bid.getBidAmount()).isEqualByComparingTo("850.25");
        assertThat(bid.getUserId()).isEqualTo(9L);
        assertThat(bid.getItemId()).isEqualTo(7L);
        assertThat(bid.getIsValid()).isZero();
        verify(bidMapper).invalidateActiveBids(7L);
        verify(bidMapper).markValidByItemAndRequestId(7L, "req-1");
    }

    @Test
    void olderOutOfOrderEventIsStoredAsInvalidAndCannotRegressTheSnapshot() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(item(2, 3L, 9L, null));
        when(bidMapper.existsByItemAndRequestId(7L, "req-old")).thenReturn(false);

        service.persist(event("req-old", 2L, 9L));

        verify(itemMapper, never()).updateSnapshotIfNewer(
                any(), any(), any(), any(), any(), any());
        verify(bidMapper, never()).invalidateActiveBids(any());
        verify(bidMapper, never()).markValidByItemAndRequestId(any(), any());
        ArgumentCaptor<Bid> bidCaptor = ArgumentCaptor.forClass(Bid.class);
        verify(bidMapper).insert(bidCaptor.capture());
        assertThat(bidCaptor.getValue().getIsValid()).isZero();
    }

    @Test
    void duplicateRequestLocksTheItemButDoesNotWriteTheBidOrSnapshotAgain() {
        AuctionItem item = item(2, 3L, 9L, null);
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(item);
        when(bidMapper.existsByItemAndRequestId(7L, "req-1")).thenReturn(true);

        service.persist(event("req-1", 3L, 9L));

        var order = inOrder(itemMapper, bidMapper);
        order.verify(itemMapper).selectByIdForUpdate(7L);
        order.verify(bidMapper).existsByItemAndRequestId(7L, "req-1");
        verify(bidMapper, never()).insert(any());
        verify(itemMapper, never()).updateSnapshotIfNewer(
                any(), any(), any(), any(), any(), any());
    }

    @Test
    void concurrentDuplicateKeyIsTreatedAsTheSameIdempotentDelivery() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(item(2, 2L, 8L, null));
        when(bidMapper.existsByItemAndRequestId(7L, "req-1")).thenReturn(false);
        when(bidMapper.insert(any())).thenThrow(new DuplicateKeyException("uk_bids_request_id"));

        assertThatCode(() -> service.persist(event("req-1", 3L, 9L)))
                .doesNotThrowAnyException();

        verify(itemMapper, never()).updateSnapshotIfNewer(
                any(), any(), any(), any(), any(), any());
        verify(bidMapper, never()).markValidByItemAndRequestId(any(), any());
    }

    @Test
    void matchingFinalVersionAndWinnerMarksTheLateWinningBidWithoutChangingTerminalSnapshot() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(item(4, 3L, 8L, 9L));
        when(bidMapper.existsByItemAndRequestId(7L, "req-final")).thenReturn(false);
        when(bidMapper.markValidByItemAndRequestId(7L, "req-final")).thenReturn(1);

        service.persist(event("req-final", 3L, 9L));

        verify(itemMapper, never()).updateSnapshotIfNewer(
                any(), any(), any(), any(), any(), any());
        verify(bidMapper).invalidateActiveBids(7L);
        verify(bidMapper).markValidByItemAndRequestId(7L, "req-final");
    }

    @Test
    void terminalBidderFromTheOldOpenSnapshotCannotInvalidateTheSettledWinner() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(item(4, 3L, 8L, 9L));
        when(bidMapper.existsByItemAndRequestId(7L, "req-loser")).thenReturn(false);

        service.persist(event("req-loser", 3L, 8L));

        verify(itemMapper, never()).updateSnapshotIfNewer(
                any(), any(), any(), any(), any(), any());
        verify(bidMapper, never()).invalidateActiveBids(any());
        verify(bidMapper, never()).markValidByItemAndRequestId(any(), any());
    }

    @Test
    void failureToMarkTheMatchingBidValidFailsTheTransaction() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(item(2, 2L, 8L, null));
        when(bidMapper.existsByItemAndRequestId(7L, "req-1")).thenReturn(false);
        when(itemMapper.updateSnapshotIfNewer(
                eq(7L), eq(3L), any(), eq(9L), eq(4), any())).thenReturn(1);
        when(bidMapper.markValidByItemAndRequestId(7L, "req-1")).thenReturn(0);

        assertThatThrownBy(() -> service.persist(event("req-1", 3L, 9L)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("req-1");
    }

    @Test
    void sameRequestIdOnDifferentItemsPersistsBothAcceptedBids() {
        AuctionItem item7 = item(2, 3L, 9L, null);
        AuctionItem item8 = item(2, 3L, 9L, null);
        item8.setId(8L);
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(item7);
        when(itemMapper.selectByIdForUpdate(8L)).thenReturn(item8);
        when(bidMapper.existsByItemAndRequestId(7L, "same-request")).thenReturn(false);
        when(bidMapper.existsByItemAndRequestId(8L, "same-request")).thenReturn(false);

        service.persist(eventForItem(7L, "same-request", 2L, 8L));
        service.persist(eventForItem(8L, "same-request", 2L, 8L));

        ArgumentCaptor<Bid> bids = ArgumentCaptor.forClass(Bid.class);
        verify(bidMapper, org.mockito.Mockito.times(2)).insert(bids.capture());
        assertThat(bids.getAllValues()).extracting(Bid::getItemId)
                .containsExactly(7L, 8L);
    }

    private AuctionItem item(int status, Long version, Long currentBidderId, Long winnerId) {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setStatus(status);
        item.setRedisVersion(version);
        item.setCurrentBidderId(currentBidderId);
        item.setWinnerId(winnerId);
        return item;
    }

    private BidAcceptedEvent event(String requestId, long version, long userId) {
        return eventForItem(7L, requestId, version, userId);
    }

    private BidAcceptedEvent eventForItem(
            long itemId, String requestId, long version, long userId) {
        return new BidAcceptedEvent(
                requestId,
                itemId,
                5L,
                "Camera",
                userId,
                new BigDecimal("850.25"),
                new BigDecimal("800.00"),
                8L,
                4,
                LocalDateTime.of(2026, 7, 26, 20, 0),
                false,
                false,
                version,
                LocalDateTime.of(2026, 7, 26, 19, 59, 58));
    }
}
