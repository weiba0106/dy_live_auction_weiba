package com.dy.liveauction.service.auction.settlement;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.common.enums.OrderStatus;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.FundFlow;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.AuctionRegistrationMapper;
import com.dy.liveauction.dao.mapper.FundFlowMapper;
import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.impl.AuctionSettlementServiceImpl;
import com.dy.liveauction.service.fund.DepositSettlementService;
import com.dy.liveauction.service.fund.impl.DepositSettlementServiceImpl;
import com.dy.liveauction.service.order.OrderService;
import com.dy.liveauction.service.order.impl.OrderServiceImpl;
import com.dy.liveauction.service.payment.scheduler.PaymentScheduleQueue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AuctionSettlementServiceImplTest {

    private final RedisBidAdjudicator redis = mock(RedisBidAdjudicator.class);
    private final AuctionItemMapper items = mock(AuctionItemMapper.class);
    private final AuctionRegistrationMapper registrations = mock(AuctionRegistrationMapper.class);
    private final UserMapper users = mock(UserMapper.class);
    private final FundFlowMapper flows = mock(FundFlowMapper.class);
    private final OrderMapper orders = mock(OrderMapper.class);
    private final PaymentScheduleQueue paymentSchedules =
            mock(PaymentScheduleQueue.class);
    private AuctionSettlementService settlement;

    @BeforeEach
    void setUp() {
        DepositSettlementService deposits =
                new DepositSettlementServiceImpl(registrations, users, flows, orders);
        OrderService orderService =
                new OrderServiceImpl(orders, paymentSchedules);
        settlement = new AuctionSettlementServiceImpl(
                redis, items, registrations, deposits, orderService);
    }

    @Test
    void soldAuctionPersistsFinalSnapshotReleasesOnlyLosersAndCreatesDiscountedOrder() {
        LocalDateTime settledAt = LocalDateTime.of(2026, 7, 26, 20, 0);
        LocalDateTime finalEnd = settledAt.minusSeconds(1);
        AuctionItem item = activeItem();
        AuctionRegistration winner = registration(101L, 9L, "80.00");
        AuctionRegistration loser = registration(102L, 10L, "80.00");
        when(redis.closeIfDue(7L, epochMillis(settledAt)))
                .thenReturn(snapshot(AuctionStatus.SOLD, 9L, "1260.00", finalEnd, 12L));
        when(items.selectByIdForUpdate(7L)).thenReturn(item);
        when(items.finalizeOpenFromSnapshot(
                7L, AuctionStatus.SOLD.getCode(), 9L,
                new BigDecimal("1260.00"), 9L, 4, finalEnd, 12L))
                .thenReturn(1);
        when(registrations.selectFrozenByItem(7L)).thenReturn(List.of(winner, loser));
        when(registrations.transitionStatus(
                eq(102L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.RELEASED.getCode()), any(LocalDateTime.class)))
                .thenReturn(1);
        when(users.releaseDeposit(10L, new BigDecimal("80.00"))).thenReturn(1);
        when(flows.insert(any(FundFlow.class))).thenReturn(1);
        when(orders.insert(any(Order.class))).thenReturn(1);

        Order result = settlement.settleDueAuction(7L, settledAt);

        assertThat(item.getStatus()).isEqualTo(AuctionStatus.SOLD.getCode());
        assertThat(item.getWinnerId()).isEqualTo(9L);
        assertThat(item.getCurrentPrice()).isEqualByComparingTo("1260.00");
        assertThat(item.getCurrentBidderId()).isEqualTo(9L);
        assertThat(item.getBidCount()).isEqualTo(4);
        assertThat(item.getActualEndTime()).isEqualTo(finalEnd);
        assertThat(item.getRedisVersion()).isEqualTo(12L);
        assertThat(result.getFinalPrice()).isEqualByComparingTo("1260.00");
        assertThat(result.getDepositAmount()).isEqualByComparingTo("80.00");
        assertThat(result.getPayableAmount()).isEqualByComparingTo("1180.00");
        assertThat(result.getStatus()).isEqualTo(OrderStatus.WAIT_PAY.getCode());
        assertThat(result.getPayDeadline()).isEqualTo(settledAt.plusMinutes(15));
        assertThat(result.getProtectUntil()).isEqualTo(settledAt.plusMinutes(18));
        assertThat(result.getVersion()).isZero();
        verify(registrations, never()).transitionStatus(
                eq(101L), any(Integer.class), any(Integer.class), any(LocalDateTime.class));

        InOrder order = inOrder(items, registrations, users, flows, orders);
        order.verify(items).finalizeOpenFromSnapshot(
                7L, AuctionStatus.SOLD.getCode(), 9L,
                new BigDecimal("1260.00"), 9L, 4, finalEnd, 12L);
        order.verify(registrations).transitionStatus(
                eq(102L), eq(1), eq(2), any(LocalDateTime.class));
        order.verify(users).releaseDeposit(10L, new BigDecimal("80.00"));
        order.verify(flows).insert(any(FundFlow.class));
        order.verify(orders).insert(result);
    }

    @Test
    void unsoldAuctionReleasesEveryFrozenDepositAndCreatesNoOrder() {
        LocalDateTime settledAt = LocalDateTime.of(2026, 7, 26, 20, 0);
        AuctionItem item = activeItem();
        AuctionRegistration first = registration(101L, 9L, "80.00");
        AuctionRegistration second = registration(102L, 10L, "80.00");
        when(redis.closeIfDue(7L, epochMillis(settledAt)))
                .thenReturn(snapshot(AuctionStatus.ENDED, null, "800.00",
                        settledAt.minusSeconds(1), 3L));
        when(items.selectByIdForUpdate(7L)).thenReturn(item);
        when(items.finalizeOpenFromSnapshot(
                eq(7L), eq(AuctionStatus.ENDED.getCode()), eq(null),
                eq(new BigDecimal("800.00")), eq(null), eq(4),
                eq(settledAt.minusSeconds(1)), eq(3L))).thenReturn(1);
        when(registrations.selectFrozenByItem(7L)).thenReturn(List.of(first, second));
        when(registrations.transitionStatus(
                anyLong(), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.RELEASED.getCode()), any(LocalDateTime.class)))
                .thenReturn(1);
        when(users.releaseDeposit(anyLong(), eq(new BigDecimal("80.00")))).thenReturn(1);
        when(flows.insert(any(FundFlow.class))).thenReturn(1);

        Order result = settlement.settleDueAuction(7L, settledAt);

        assertThat(result).isNull();
        assertThat(item.getStatus()).isEqualTo(AuctionStatus.ENDED.getCode());
        assertThat(item.getWinnerId()).isNull();
        verify(users).releaseDeposit(9L, new BigDecimal("80.00"));
        verify(users).releaseDeposit(10L, new BigDecimal("80.00"));
        verify(orders, never()).insert(any());
    }

    @Test
    void repeatedSettlementOfTerminalMysqlAuctionDoesNotRepeatFundsOrOrder() {
        LocalDateTime settledAt = LocalDateTime.of(2026, 7, 26, 20, 0);
        AuctionItem terminal = activeItem();
        terminal.setStatus(AuctionStatus.SOLD.getCode());
        terminal.setWinnerId(9L);
        Order existing = new Order();
        existing.setId(88L);
        existing.setItemId(7L);
        when(redis.closeIfDue(7L, epochMillis(settledAt)))
                .thenReturn(snapshot(AuctionStatus.SOLD, 9L, "1260.00",
                        settledAt.minusSeconds(1), 12L));
        when(items.selectByIdForUpdate(7L)).thenReturn(terminal);
        when(orders.selectByItemId(7L)).thenReturn(existing);

        Order result = settlement.settleDueAuction(7L, settledAt);

        assertThat(result).isSameAs(existing);
        verify(registrations, never()).selectFrozenByItem(anyLong());
        verify(registrations, never()).transitionStatus(
                anyLong(), any(Integer.class), any(Integer.class), any(LocalDateTime.class));
        verify(users, never()).releaseDeposit(anyLong(), any());
        verify(flows, never()).insert(any());
        verify(orders, never()).insert(any());
        verify(items, never()).finalizeOpenFromSnapshot(
                any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void soldAuctionWithoutFrozenWinnerFailsBeforeReleasingLosersOrCreatingOrder() {
        LocalDateTime settledAt = LocalDateTime.of(2026, 7, 26, 20, 0);
        AuctionRegistration loser = registration(102L, 10L, "80.00");
        when(redis.closeIfDue(7L, epochMillis(settledAt)))
                .thenReturn(snapshot(AuctionStatus.SOLD, 9L, "1260.00",
                        settledAt.minusSeconds(1), 12L));
        when(items.selectByIdForUpdate(7L)).thenReturn(activeItem());
        when(registrations.selectFrozenByItem(7L)).thenReturn(List.of(loser));

        assertThatThrownBy(() -> settlement.settleDueAuction(7L, settledAt))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("winner");

        verify(users, never()).releaseDeposit(anyLong(), any());
        verify(flows, never()).insert(any());
        verify(orders, never()).insert(any());
    }

    @Test
    void guardedFinalUpdateFailureStopsBeforeFundsAndOrder() {
        LocalDateTime settledAt = LocalDateTime.of(2026, 7, 26, 20, 0);
        AuctionRegistration winner = registration(101L, 9L, "80.00");
        when(redis.closeIfDue(7L, epochMillis(settledAt)))
                .thenReturn(snapshot(AuctionStatus.SOLD, 9L, "1260.00",
                        settledAt.minusSeconds(1), 12L));
        when(items.selectByIdForUpdate(7L)).thenReturn(activeItem());
        when(registrations.selectFrozenByItem(7L)).thenReturn(List.of(winner));

        assertThatThrownBy(() -> settlement.settleDueAuction(7L, settledAt))
                .isInstanceOf(RuntimeException.class);

        verify(users, never()).releaseDeposit(anyLong(), any());
        verify(flows, never()).insert(any());
        verify(orders, never()).insert(any());
    }

    @Test
    void orderInsertReturningZeroFailsSettlement() {
        LocalDateTime settledAt = LocalDateTime.of(2026, 7, 26, 20, 0);
        LocalDateTime finalEnd = settledAt.minusSeconds(1);
        AuctionRegistration winner = registration(101L, 9L, "80.00");
        when(redis.closeIfDue(7L, epochMillis(settledAt)))
                .thenReturn(snapshot(AuctionStatus.SOLD, 9L, "1260.00",
                        finalEnd, 12L));
        when(items.selectByIdForUpdate(7L)).thenReturn(activeItem());
        when(items.finalizeOpenFromSnapshot(
                7L, AuctionStatus.SOLD.getCode(), 9L,
                new BigDecimal("1260.00"), 9L, 4, finalEnd, 12L))
                .thenReturn(1);
        when(registrations.selectFrozenByItem(7L)).thenReturn(List.of(winner));

        assertThatThrownBy(() -> settlement.settleDueAuction(7L, settledAt))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("order");
    }

    @Test
    void notDueRedisResultLeavesMysqlAndFundsUntouched() {
        LocalDateTime settledAt = LocalDateTime.of(2026, 7, 26, 20, 0);
        when(redis.closeIfDue(7L, epochMillis(settledAt))).thenReturn(null);

        assertThat(settlement.settleDueAuction(7L, settledAt)).isNull();

        verifyNoInteractions(items, registrations, users, flows, orders);
    }

    private AuctionItem activeItem() {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setRoomId(5L);
        item.setMerchantId(3L);
        item.setStatus(AuctionStatus.ACTIVE.getCode());
        item.setCurrentPrice(new BigDecimal("800.00"));
        item.setBidCount(0);
        item.setRedisVersion(0L);
        return item;
    }

    private AuctionRegistration registration(Long id, Long userId, String amount) {
        AuctionRegistration registration = new AuctionRegistration();
        registration.setId(id);
        registration.setItemId(7L);
        registration.setUserId(userId);
        registration.setDepositAmount(new BigDecimal(amount));
        registration.setStatus(RegistrationStatus.FROZEN.getCode());
        return registration;
    }

    private RedisAuctionSnapshot snapshot(
            AuctionStatus status, Long bidderId, String price,
            LocalDateTime endTime, Long version) {
        return new RedisAuctionSnapshot(
                new BigDecimal(price), bidderId, 4, endTime, status.getCode(), version);
    }

    private long epochMillis(LocalDateTime time) {
        return time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
