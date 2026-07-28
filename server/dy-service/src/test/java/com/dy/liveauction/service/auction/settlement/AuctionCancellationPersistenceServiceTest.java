package com.dy.liveauction.service.auction.settlement;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService.PendingCancellationResult;
import com.dy.liveauction.service.fund.DepositSettlementService;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuctionCancellationPersistenceServiceTest {

    private final AuctionItemMapper items = mock(AuctionItemMapper.class);
    private final DepositSettlementService deposits =
            mock(DepositSettlementService.class);
    private final AuctionCancellationPersistenceService persistence =
            new AuctionCancellationPersistenceService(items, deposits);

    @Test
    void pendingCancellationLocksMysqlThenMarksTerminalAndReleasesAllInOneCall() {
        AuctionItem pending = item(AuctionStatus.PENDING);
        when(items.selectByIdForUpdate(7L)).thenReturn(pending);
        when(items.cancelPendingIfPending(7L, "merchant cancelled")).thenReturn(1);

        PendingCancellationResult result =
                persistence.cancelPendingIfPending(7L, 3L, "merchant cancelled");

        assertThat(result).isEqualTo(PendingCancellationResult.CANCELLED);
        InOrder order = inOrder(items, deposits);
        order.verify(items).selectByIdForUpdate(7L);
        order.verify(items).cancelPendingIfPending(7L, "merchant cancelled");
        order.verify(deposits).releaseAll(7L, "AUCTION_CANCELLED");
    }

    @Test
    void pendingConditionalUpdateFailureDoesNotReleaseFunds() {
        when(items.selectByIdForUpdate(7L))
                .thenReturn(item(AuctionStatus.PENDING));
        when(items.cancelPendingIfPending(7L, "merchant cancelled")).thenReturn(0);

        assertThatThrownBy(() ->
                persistence.cancelPendingIfPending(7L, 3L, "merchant cancelled"))
                .isInstanceOf(RuntimeException.class);

        verify(deposits, never()).releaseAll(any(), any());
    }

    @Test
    void rowLockSeeingActiveSignalsRedisFirstPathWithoutReleasingFunds() {
        when(items.selectByIdForUpdate(7L))
                .thenReturn(item(AuctionStatus.ACTIVE));

        assertThat(persistence.cancelPendingIfPending(7L, 3L, "merchant cancelled"))
                .isEqualTo(PendingCancellationResult.ACTIVE);

        verify(items, never()).cancelPendingIfPending(any(), any());
        verify(deposits, never()).releaseAll(any(), any());
    }

    @Test
    void activeCancellationRequiresAnAtomicCancelledRedisSnapshot() {
        AuctionItem active = item(AuctionStatus.ACTIVE);
        when(items.selectByIdForUpdate(7L)).thenReturn(active);
        RedisAuctionSnapshot stillSold = new RedisAuctionSnapshot(
                new BigDecimal("900.00"), 9L, 5, LocalDateTime.now(),
                AuctionStatus.SOLD.getCode(), 6L);

        assertThatThrownBy(() ->
                persistence.persistActiveCancellation(
                        7L, 3L, "merchant cancelled", stillSold))
                .isInstanceOf(RuntimeException.class);

        verify(items, never()).cancelOpenFromSnapshot(
                any(), any(), any(), any(), any(), any(), any());
        verify(deposits, never()).releaseAll(any(), any());
    }

    @Test
    void activeCancellationPersistsTheRedisFinalSnapshotBeforeReleasingFunds() {
        AuctionItem active = item(AuctionStatus.ACTIVE);
        when(items.selectByIdForUpdate(7L)).thenReturn(active);
        LocalDateTime end = LocalDateTime.of(2026, 7, 26, 20, 30);
        RedisAuctionSnapshot cancelled = new RedisAuctionSnapshot(
                new BigDecimal("900.00"), 9L, 5, end,
                AuctionStatus.CANCELLED.getCode(), 6L);
        when(items.cancelOpenFromSnapshot(
                7L, "merchant cancelled", new BigDecimal("900.00"),
                9L, 5, end, 6L)).thenReturn(1);

        persistence.persistActiveCancellation(7L, 3L, "merchant cancelled", cancelled);

        verify(items).cancelOpenFromSnapshot(
                7L, "merchant cancelled", new BigDecimal("900.00"),
                9L, 5, end, 6L);
        verify(deposits).releaseAll(7L, "AUCTION_CANCELLED");
    }

    @Test
    void guardedActiveCancellationUpdateFailureDoesNotReleaseFunds() {
        when(items.selectByIdForUpdate(7L))
                .thenReturn(item(AuctionStatus.ACTIVE));
        RedisAuctionSnapshot cancelled = new RedisAuctionSnapshot(
                new BigDecimal("900.00"), 9L, 5, LocalDateTime.now(),
                AuctionStatus.CANCELLED.getCode(), 6L);

        assertThatThrownBy(() -> persistence.persistActiveCancellation(
                7L, 3L, "merchant cancelled", cancelled))
                .isInstanceOf(RuntimeException.class);

        verify(deposits, never()).releaseAll(any(), any());
    }

    @Test
    void repeatedCancellationReturnsWithoutRepeatingFundsOrWrites() {
        AuctionItem cancelled = item(AuctionStatus.CANCELLED);
        when(items.selectByIdForUpdate(7L)).thenReturn(cancelled);

        persistence.persistActiveCancellation(7L, 3L, "merchant cancelled",
                new RedisAuctionSnapshot(new BigDecimal("900.00"), 9L, 5,
                        LocalDateTime.now(), AuctionStatus.CANCELLED.getCode(), 6L));

        verify(items, never()).cancelOpenFromSnapshot(
                any(), any(), any(), any(), any(), any(), any());
        verify(deposits, never()).releaseAll(any(), any());
    }

    @Test
    void nonOwnerPendingCancellationCannotWriteOrReleaseFunds() {
        when(items.selectByIdForUpdate(7L)).thenReturn(item(AuctionStatus.PENDING));

        assertThatThrownBy(() ->
                persistence.cancelPendingIfPending(7L, 99L, "not mine"))
                .isInstanceOf(com.dy.liveauction.common.exception.BizException.class)
                .extracting(error -> ((com.dy.liveauction.common.exception.BizException) error).getCode())
                .isEqualTo(403);

        verify(items, never()).cancelPendingIfPending(any(), any());
        verifyNoInteractions(deposits);
    }

    @Test
    void nonOwnerActivePersistenceCannotReleaseFunds() {
        when(items.selectByIdForUpdate(7L)).thenReturn(item(AuctionStatus.ACTIVE));

        assertThatThrownBy(() -> persistence.persistActiveCancellation(
                7L, 99L, "not mine",
                new RedisAuctionSnapshot(new BigDecimal("900.00"), 9L, 5,
                        LocalDateTime.now(), AuctionStatus.CANCELLED.getCode(), 6L)))
                .isInstanceOf(com.dy.liveauction.common.exception.BizException.class)
                .extracting(error -> ((com.dy.liveauction.common.exception.BizException) error).getCode())
                .isEqualTo(403);

        verify(deposits, never()).releaseAll(any(), any());
    }

    private AuctionItem item(AuctionStatus status) {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setMerchantId(3L);
        item.setStatus(status.getCode());
        return item;
    }
}
