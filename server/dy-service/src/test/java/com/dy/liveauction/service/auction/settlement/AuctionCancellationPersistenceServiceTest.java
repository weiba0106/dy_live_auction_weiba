package com.dy.liveauction.service.auction.settlement;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService;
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

        persistence.persist(7L, "merchant cancelled", null);

        assertThat(pending.getStatus()).isEqualTo(AuctionStatus.CANCELLED.getCode());
        assertThat(pending.getCancelReason()).isEqualTo("merchant cancelled");
        InOrder order = inOrder(items, deposits);
        order.verify(items).selectByIdForUpdate(7L);
        order.verify(items).updateById(pending);
        order.verify(deposits).releaseAll(7L, "AUCTION_CANCELLED");
    }

    @Test
    void activeCancellationRequiresAnAtomicCancelledRedisSnapshot() {
        AuctionItem active = item(AuctionStatus.ACTIVE);
        when(items.selectByIdForUpdate(7L)).thenReturn(active);
        RedisAuctionSnapshot stillSold = new RedisAuctionSnapshot(
                new BigDecimal("900.00"), 9L, 5, LocalDateTime.now(),
                AuctionStatus.SOLD.getCode(), 6L);

        assertThatThrownBy(() ->
                persistence.persist(7L, "merchant cancelled", stillSold))
                .isInstanceOf(RuntimeException.class);

        verify(items, never()).updateById(any());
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

        persistence.persist(7L, "merchant cancelled", cancelled);

        assertThat(active.getStatus()).isEqualTo(AuctionStatus.CANCELLED.getCode());
        assertThat(active.getCurrentPrice()).isEqualByComparingTo("900.00");
        assertThat(active.getCurrentBidderId()).isEqualTo(9L);
        assertThat(active.getActualEndTime()).isEqualTo(end);
        assertThat(active.getRedisVersion()).isEqualTo(6L);
        verify(deposits).releaseAll(7L, "AUCTION_CANCELLED");
    }

    @Test
    void repeatedCancellationReturnsWithoutRepeatingFundsOrWrites() {
        AuctionItem cancelled = item(AuctionStatus.CANCELLED);
        when(items.selectByIdForUpdate(7L)).thenReturn(cancelled);

        persistence.persist(7L, "merchant cancelled",
                new RedisAuctionSnapshot(new BigDecimal("900.00"), 9L, 5,
                        LocalDateTime.now(), AuctionStatus.CANCELLED.getCode(), 6L));

        verify(items, never()).updateById(any());
        verify(deposits, never()).releaseAll(any(), any());
    }

    private AuctionItem item(AuctionStatus status) {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setStatus(status.getCode());
        return item;
    }
}
