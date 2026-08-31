package com.dy.liveauction.service.fund;

import com.dy.liveauction.common.enums.FundFlowStatus;
import com.dy.liveauction.common.enums.FundFlowType;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.FundFlow;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.AuctionRegistrationMapper;
import com.dy.liveauction.dao.mapper.FundFlowMapper;
import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.fund.impl.DepositSettlementServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.math.BigDecimal;
import java.time.LocalDateTime;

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

class DepositSettlementServiceImplTest {

    private final AuctionRegistrationMapper registrations = mock(AuctionRegistrationMapper.class);
    private final UserMapper users = mock(UserMapper.class);
    private final FundFlowMapper flows = mock(FundFlowMapper.class);
    private final OrderMapper orders = mock(OrderMapper.class);
    private DepositSettlementService service;

    @BeforeEach
    void setUp() {
        service = new DepositSettlementServiceImpl(registrations, users, flows, orders);
    }

    @Test
    void releaseMovesExactlyTheDepositFromFrozenBackToAvailableBeforeWritingStableLedger() {
        AuctionRegistration registration = frozenRegistration();
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(registration);
        when(registrations.transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.RELEASED.getCode()), any(LocalDateTime.class)))
                .thenReturn(1);
        when(users.releaseDeposit(9L, new BigDecimal("80.00"))).thenReturn(1);
        when(flows.insert(any(FundFlow.class))).thenReturn(1);

        service.release(7L, 9L, "AUCTION_LOST");

        ArgumentCaptor<FundFlow> captured = ArgumentCaptor.forClass(FundFlow.class);
        InOrder order = inOrder(registrations, users, flows);
        order.verify(registrations).transitionStatus(
                eq(101L), eq(1), eq(2), any(LocalDateTime.class));
        order.verify(users).releaseDeposit(9L, new BigDecimal("80.00"));
        order.verify(flows).insert(captured.capture());
        FundFlow flow = captured.getValue();
        assertThat(flow.getBizNo()).isEqualTo("DEPOSIT_RELEASE:7:9");
        assertThat(flow.getFlowNo()).isEqualTo("DEPOSIT_RELEASE:7:9");
        assertThat(flow.getAmount()).isEqualByComparingTo("80.00");
        assertThat(flow.getType()).isEqualTo(FundFlowType.DEPOSIT_RELEASE.getCode());
        assertThat(flow.getStatus()).isEqualTo(FundFlowStatus.SUCCESS.getCode());
    }

    @Test
    void repeatedReleaseDoesNotMoveMoneyOrWriteAnotherLedger() {
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration());
        when(registrations.transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.RELEASED.getCode()), any(LocalDateTime.class)))
                .thenReturn(0);

        service.release(7L, 9L, "AUCTION_LOST");

        verifyNoInteractions(users, flows);
    }

    @Test
    void releaseBalanceFailureStopsBeforeLedgerAndPropagatesForTransactionRollback() {
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration());
        when(registrations.transitionStatus(
                eq(101L), eq(1), eq(2), any(LocalDateTime.class))).thenReturn(1);
        when(users.releaseDeposit(9L, new BigDecimal("80.00"))).thenReturn(0);

        assertThatThrownBy(() -> service.release(7L, 9L, "AUCTION_LOST"))
                .isInstanceOf(BizException.class);

        verify(flows, never()).insert(any());
    }

    @Test
    void releaseLedgerInsertReturningZeroThrowsForTransactionRollback() {
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration());
        when(registrations.transitionStatus(
                eq(101L), eq(1), eq(2), any(LocalDateTime.class))).thenReturn(1);
        when(users.releaseDeposit(9L, new BigDecimal("80.00"))).thenReturn(1);

        assertThatThrownBy(() -> service.release(7L, 9L, "AUCTION_LOST"))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("ledger");
    }

    @Test
    void offsetWinnerChangesRegistrationAndLedgerButDoesNotTouchFrozenBalance() {
        Order order = winnerOrder();
        when(orders.selectById(88L)).thenReturn(order);
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration());
        when(registrations.transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.OFFSET.getCode()), any(LocalDateTime.class)))
                .thenReturn(1);
        when(flows.insert(any(FundFlow.class))).thenReturn(1);

        service.offsetWinner(88L);

        verifyNoInteractions(users);
        ArgumentCaptor<FundFlow> captured = ArgumentCaptor.forClass(FundFlow.class);
        verify(flows).insert(captured.capture());
        assertThat(captured.getValue().getBizNo()).isEqualTo("DEPOSIT_OFFSET:88");
        assertThat(captured.getValue().getOrderId()).isEqualTo(88L);
        assertThat(captured.getValue().getType())
                .isEqualTo(FundFlowType.DEPOSIT_OFFSET.getCode());
    }

    @Test
    void repeatedOffsetIsIdempotent() {
        when(orders.selectById(88L)).thenReturn(winnerOrder());
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration());
        when(registrations.transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.OFFSET.getCode()), any(LocalDateTime.class)))
                .thenReturn(0);

        service.offsetWinner(88L);

        verifyNoInteractions(users, flows);
    }

    @Test
    void offsetLedgerInsertReturningZeroThrowsForTransactionRollback() {
        when(orders.selectById(88L)).thenReturn(winnerOrder());
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration());
        when(registrations.transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.OFFSET.getCode()), any(LocalDateTime.class)))
                .thenReturn(1);

        assertThatThrownBy(() -> service.offsetWinner(88L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("ledger");
    }

    @Test
    void forfeitWinnerRemovesExactlyTheDepositFromFrozenBeforeWritingLedger() {
        when(orders.selectById(88L)).thenReturn(winnerOrder());
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration());
        when(registrations.transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.FORFEITED.getCode()), any(LocalDateTime.class)))
                .thenReturn(1);
        when(users.forfeitDeposit(9L, new BigDecimal("80.00"))).thenReturn(1);
        when(flows.insert(any(FundFlow.class))).thenReturn(1);

        service.forfeitWinner(88L);

        ArgumentCaptor<FundFlow> captured = ArgumentCaptor.forClass(FundFlow.class);
        InOrder sequence = inOrder(registrations, users, flows);
        sequence.verify(registrations).transitionStatus(
                eq(101L), eq(1), eq(4), any(LocalDateTime.class));
        sequence.verify(users).forfeitDeposit(9L, new BigDecimal("80.00"));
        sequence.verify(flows).insert(captured.capture());
        assertThat(captured.getValue().getBizNo()).isEqualTo("DEPOSIT_FORFEIT:88");
        assertThat(captured.getValue().getType())
                .isEqualTo(FundFlowType.DEPOSIT_FORFEIT.getCode());
    }

    @Test
    void repeatedForfeitDoesNotMoveMoneyOrWriteAnotherLedger() {
        when(orders.selectById(88L)).thenReturn(winnerOrder());
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration());
        when(registrations.transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.FORFEITED.getCode()), any(LocalDateTime.class)))
                .thenReturn(0);

        service.forfeitWinner(88L);

        verify(users, never()).forfeitDeposit(anyLong(), any());
        verify(flows, never()).insert(any());
    }

    @Test
    void forfeitLedgerInsertReturningZeroThrowsForTransactionRollback() {
        when(orders.selectById(88L)).thenReturn(winnerOrder());
        when(registrations.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration());
        when(registrations.transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.FORFEITED.getCode()), any(LocalDateTime.class)))
                .thenReturn(1);
        when(users.forfeitDeposit(9L, new BigDecimal("80.00"))).thenReturn(1);

        assertThatThrownBy(() -> service.forfeitWinner(88L))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("ledger");
    }

    private AuctionRegistration frozenRegistration() {
        AuctionRegistration registration = new AuctionRegistration();
        registration.setId(101L);
        registration.setItemId(7L);
        registration.setUserId(9L);
        registration.setDepositAmount(new BigDecimal("80.00"));
        registration.setStatus(RegistrationStatus.FROZEN.getCode());
        return registration;
    }

    private Order winnerOrder() {
        Order order = new Order();
        order.setId(88L);
        order.setItemId(7L);
        order.setBuyerId(9L);
        order.setDepositAmount(new BigDecimal("80.00"));
        return order;
    }
}
