package com.dy.liveauction.service.payment;

import com.dy.liveauction.common.enums.FundFlowType;
import com.dy.liveauction.common.enums.OrderStatus;
import com.dy.liveauction.common.enums.PaymentStatus;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.FundFlow;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.entity.PaymentRecord;
import com.dy.liveauction.dao.mapper.AuctionRegistrationMapper;
import com.dy.liveauction.dao.mapper.FundFlowMapper;
import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.dao.mapper.PaymentRecordMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.fund.DepositSettlementService;
import com.dy.liveauction.service.fund.impl.DepositSettlementServiceImpl;
import com.dy.liveauction.service.payment.dto.PaymentRequest;
import com.dy.liveauction.service.payment.dto.PaymentResultVO;
import com.dy.liveauction.service.payment.gateway.SimulatedPaymentGateway;
import com.dy.liveauction.service.payment.impl.PaymentServiceImpl;
import com.dy.liveauction.service.payment.scheduler.PaymentScheduleQueue;
import com.dy.liveauction.service.order.impl.OrderServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PaymentServiceImplTest {

    private static final LocalDateTime DEADLINE =
            LocalDateTime.now().plusHours(1).withNano(0);
    private static final LocalDateTime PROTECT_UNTIL = DEADLINE.plusMinutes(3);

    private final OrderMapper orders = mock(OrderMapper.class);
    private final PaymentRecordMapper payments = mock(PaymentRecordMapper.class);
    private final UserMapper users = mock(UserMapper.class);
    private final FundFlowMapper flows = mock(FundFlowMapper.class);
    private final AuctionRegistrationMapper registrations =
            mock(AuctionRegistrationMapper.class);
    private final PaymentScheduleQueue schedules = mock(PaymentScheduleQueue.class);
    private PaymentService service;

    @BeforeEach
    void setUp() {
        DepositSettlementService deposits =
                new DepositSettlementServiceImpl(registrations, users, flows, orders);
        SimulatedPaymentGateway gateway = new SimulatedPaymentGateway(payments);
        service = new PaymentServiceImpl(
                orders, payments, users, flows, deposits, gateway, schedules, true);
        when(payments.insert(any(PaymentRecord.class))).thenAnswer(invocation -> {
            PaymentRecord record = invocation.getArgument(0);
            record.setId(501L);
            return 1;
        });
        when(payments.transitionStatus(
                anyString(), any(Integer.class), any(Integer.class),
                any(LocalDateTime.class))).thenReturn(1);
        when(flows.insert(any(FundFlow.class))).thenReturn(1);
        when(registrations.transitionStatus(
                anyLong(), any(Integer.class), any(Integer.class),
                any(LocalDateTime.class))).thenReturn(1);
    }

    @Test
    void defaultSuccessWinsBothVersionedCasAndChargesOnlyTailWhileOffsettingDeposit() {
        Order waitPay = order(OrderStatus.WAIT_PAY, 0L);
        when(orders.selectById(11L)).thenReturn(waitPay);
        when(orders.transition(11L, 1, 4, 0L)).thenReturn(1);
        when(orders.transition(11L, 4, 2, 1L)).thenReturn(1);
        when(users.settleDepositAndTail(
                9L, money("80.00"), money("1180.00"))).thenReturn(1);
        when(registrations.selectByItemAndUser(7L, 9L))
                .thenReturn(frozenRegistration());

        PaymentResultVO result = service.pay(11L, 9L, new PaymentRequest());

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.PAID.getCode());
        assertThat(result.getPaymentStatus()).isEqualTo(PaymentStatus.SUCCESS.getCode());
        assertThat(result.getAmount()).isEqualByComparingTo("1180.00");
        verify(orders).transition(11L, 1, 4, 0L);
        verify(orders).transition(11L, 4, 2, 1L);
        verify(users).settleDepositAndTail(
                9L, money("80.00"), money("1180.00"));
        verify(registrations).transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.OFFSET.getCode()), any(LocalDateTime.class));

        ArgumentCaptor<FundFlow> captured = ArgumentCaptor.forClass(FundFlow.class);
        verify(flows, org.mockito.Mockito.times(2)).insert(captured.capture());
        assertThat(captured.getAllValues())
                .extracting(FundFlow::getType)
                .containsExactlyInAnyOrder(
                        FundFlowType.DEPOSIT_OFFSET.getCode(),
                        FundFlowType.PAYMENT.getCode());
        FundFlow paymentFlow = captured.getAllValues().stream()
                .filter(flow -> flow.getType() == FundFlowType.PAYMENT.getCode())
                .findFirst().orElseThrow();
        assertThat(paymentFlow.getAmount()).isEqualByComparingTo("1180.00");
        assertThat(paymentFlow.getBizNo()).startsWith("PAYMENT:");
        assertThat(paymentFlow.getFlowNo()).isEqualTo(paymentFlow.getBizNo());
    }

    @Test
    void losingInitialCasReloadsCurrentAttemptWithoutCreatingPaymentOrMovingFunds() {
        Order waitPay = order(OrderStatus.WAIT_PAY, 0L);
        Order paying = order(OrderStatus.PAYING, 1L);
        PaymentRecord active = payment(PaymentStatus.PROCESSING, "PROCESSING");
        when(orders.selectById(11L)).thenReturn(waitPay);
        when(orders.selectByIdForUpdate(11L)).thenReturn(paying);
        when(orders.transition(11L, 1, 4, 0L)).thenReturn(0);
        when(payments.selectActiveByOrderForUpdate(11L)).thenReturn(active);

        PaymentResultVO result =
                service.pay(11L, 9L, PaymentRequest.withMode("SUCCESS"));

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.PAYING.getCode());
        assertThat(result.getPayNo()).isEqualTo("PAY-11-A");
        verify(payments, never()).insert(any());
        verifyNoInteractions(users, registrations, flows);
        verify(orders, never()).transition(11L, 4, 2, 1L);
    }

    @Test
    void immediateFailureReturnsToWaitPayWithAdvancedVersionAndAllowsSafeRetry() {
        Order firstAttempt = order(OrderStatus.WAIT_PAY, 0L);
        Order retry = order(OrderStatus.WAIT_PAY, 2L);
        when(orders.selectById(11L))
                .thenReturn(firstAttempt, retry, retry);
        when(orders.transition(11L, 1, 4, 0L)).thenReturn(1);
        when(orders.transition(11L, 4, 1, 1L)).thenReturn(1);
        when(orders.transition(11L, 1, 4, 2L)).thenReturn(1);
        when(orders.transition(11L, 4, 2, 3L)).thenReturn(1);
        when(users.settleDepositAndTail(
                9L, money("80.00"), money("1180.00"))).thenReturn(1);
        when(registrations.selectByItemAndUser(7L, 9L))
                .thenReturn(frozenRegistration());

        PaymentResultVO failed =
                service.pay(11L, 9L, PaymentRequest.withMode("FAILED"));
        PaymentResultVO paid =
                service.pay(11L, 9L, PaymentRequest.withMode("SUCCESS"));

        assertThat(failed.getOrderStatus()).isEqualTo(OrderStatus.WAIT_PAY.getCode());
        assertThat(failed.getPaymentStatus()).isEqualTo(PaymentStatus.FAILED.getCode());
        assertThat(paid.getOrderStatus()).isEqualTo(OrderStatus.PAID.getCode());
        verify(payments, org.mockito.Mockito.times(2)).insert(any(PaymentRecord.class));
        verify(users, org.mockito.Mockito.times(1)).settleDepositAndTail(
                9L, money("80.00"), money("1180.00"));
    }

    @Test
    void paymentClickAfterDeadlineClosesAndForfeitsBeforeCreatingAnAttempt() {
        Order expired = order(OrderStatus.WAIT_PAY, 0L);
        expired.setPayDeadline(LocalDateTime.now().minusSeconds(1));
        when(orders.selectById(11L)).thenReturn(expired);
        when(orders.selectByIdForUpdate(11L)).thenReturn(expired);
        when(orders.transition(11L, 1, 3, 0L)).thenReturn(1);
        when(registrations.selectByItemAndUser(7L, 9L))
                .thenReturn(frozenRegistration());
        when(users.forfeitDeposit(9L, money("80.00"))).thenReturn(1);

        PaymentResultVO result =
                service.pay(11L, 9L, PaymentRequest.withMode("SUCCESS"));

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.CLOSED.getCode());
        verify(users).forfeitDeposit(9L, money("80.00"));
        verify(payments, never()).insert(any(PaymentRecord.class));
        verify(users, never()).settleDepositAndTail(anyLong(), any(), any());
    }

    @Test
    void processingAtDeadlineMovesIntoProtectionWithoutForfeiting() {
        Order paying = order(OrderStatus.PAYING, 1L);
        PaymentRecord active = payment(PaymentStatus.PROCESSING, "PROCESSING");
        when(orders.selectById(11L)).thenReturn(paying);
        when(payments.selectActiveByOrder(11L)).thenReturn(active);
        when(orders.transition(11L, 4, 5, 1L)).thenReturn(1);

        service.handleDeadline(11L, DEADLINE);

        verify(orders).transition(11L, 4, 5, 1L);
        verify(schedules).scheduleConfirmation(11L, PROTECT_UNTIL);
        verify(registrations, never()).transitionStatus(
                anyLong(), any(Integer.class),
                eq(RegistrationStatus.FORFEITED.getCode()), any(LocalDateTime.class));
        verify(users, never()).forfeitDeposit(anyLong(), any());
    }

    @Test
    void protectionSuccessPaysAndOffsetsUsingConfirmingVersion() {
        Order confirming = order(OrderStatus.PAY_CONFIRMING, 2L);
        PaymentRecord active = payment(PaymentStatus.PROCESSING, "SUCCESS");
        when(orders.selectById(11L)).thenReturn(confirming);
        when(payments.selectLatestByOrder(11L)).thenReturn(active);
        when(orders.transition(11L, 5, 2, 2L)).thenReturn(1);
        when(users.settleDepositAndTail(
                9L, money("80.00"), money("1180.00"))).thenReturn(1);
        when(registrations.selectByItemAndUser(7L, 9L))
                .thenReturn(frozenRegistration());

        service.handleProtectionEnd(11L, PROTECT_UNTIL);

        verify(users).settleDepositAndTail(
                9L, money("80.00"), money("1180.00"));
        verify(registrations).transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.OFFSET.getCode()), any(LocalDateTime.class));
        verify(users, never()).forfeitDeposit(anyLong(), any());
    }

    @Test
    void stillProcessingAtProtectionEndClosesAndForfeitsExactlyOnce() {
        Order confirming = order(OrderStatus.PAY_CONFIRMING, 2L);
        PaymentRecord active = payment(PaymentStatus.PROCESSING, "PROCESSING");
        when(orders.selectById(11L)).thenReturn(confirming);
        when(payments.selectLatestByOrder(11L)).thenReturn(active);
        when(orders.transition(11L, 5, 3, 2L)).thenReturn(1);
        when(registrations.selectByItemAndUser(7L, 9L))
                .thenReturn(frozenRegistration());
        when(users.forfeitDeposit(9L, money("80.00"))).thenReturn(1);

        service.handleProtectionEnd(11L, PROTECT_UNTIL);

        verify(users).forfeitDeposit(9L, money("80.00"));
        verify(registrations).transitionStatus(
                eq(101L), eq(RegistrationStatus.FROZEN.getCode()),
                eq(RegistrationStatus.FORFEITED.getCode()), any(LocalDateTime.class));
        verify(users, never()).settleDepositAndTail(anyLong(), any(), any());
    }

    @Test
    void failedAtProtectionEndClosesAndForfeits() {
        Order confirming = order(OrderStatus.PAY_CONFIRMING, 2L);
        PaymentRecord failed = payment(PaymentStatus.FAILED, "FAILED");
        when(orders.selectById(11L)).thenReturn(confirming);
        when(payments.selectLatestByOrder(11L)).thenReturn(failed);
        when(orders.transition(11L, 5, 3, 2L)).thenReturn(1);
        when(registrations.selectByItemAndUser(7L, 9L))
                .thenReturn(frozenRegistration());
        when(users.forfeitDeposit(9L, money("80.00"))).thenReturn(1);

        service.handleProtectionEnd(11L, PROTECT_UNTIL);

        verify(users).forfeitDeposit(9L, money("80.00"));
        verify(payments).transitionStatus(
                eq("PAY-11-A"), eq(PaymentStatus.FAILED.getCode()),
                eq(PaymentStatus.CLOSED.getCode()), any(LocalDateTime.class));
    }

    @Test
    void waitPayDeadlineCasWinnerClosesAndForfeitsInTheSameServiceOperation() {
        Order waitPay = order(OrderStatus.WAIT_PAY, 0L);
        when(orders.selectById(11L)).thenReturn(waitPay);
        when(orders.transition(11L, 1, 3, 0L)).thenReturn(1);
        when(registrations.selectByItemAndUser(7L, 9L))
                .thenReturn(frozenRegistration());
        when(users.forfeitDeposit(9L, money("80.00"))).thenReturn(1);

        service.handleDeadline(11L, DEADLINE);

        verify(users).forfeitDeposit(9L, money("80.00"));
        verify(flows).insert(any(FundFlow.class));
    }

    @Test
    void waitPayDeadlineCasLoserReloadsWithoutAnyDepositAction() {
        Order waitPay = order(OrderStatus.WAIT_PAY, 0L);
        Order paid = order(OrderStatus.PAID, 1L);
        when(orders.selectById(11L)).thenReturn(waitPay);
        when(orders.selectByIdForUpdate(11L)).thenReturn(paid);
        when(orders.transition(11L, 1, 3, 0L)).thenReturn(0);

        service.handleDeadline(11L, DEADLINE);

        verify(orders).selectByIdForUpdate(11L);
        verifyNoInteractions(users, registrations, flows);
    }

    @Test
    void protectionCloseCasLoserNeverTouchesDepositOrPaymentRecord() {
        Order confirming = order(OrderStatus.PAY_CONFIRMING, 2L);
        PaymentRecord active = payment(PaymentStatus.PROCESSING, "PROCESSING");
        when(orders.selectById(11L)).thenReturn(confirming);
        when(orders.selectByIdForUpdate(11L))
                .thenReturn(order(OrderStatus.PAID, 3L));
        when(payments.selectLatestByOrder(11L)).thenReturn(active);
        when(orders.transition(11L, 5, 3, 2L)).thenReturn(0);

        service.handleProtectionEnd(11L, PROTECT_UNTIL);

        verifyNoInteractions(users, registrations, flows);
        verify(payments, never()).transitionStatus(
                anyString(), any(Integer.class), any(Integer.class),
                any(LocalDateTime.class));
    }

    @Test
    void closedLateSuccessWritesPairedLedgersAndRefundsWithoutChangingAnyBalance() {
        Order closed = order(OrderStatus.CLOSED, 3L);
        PaymentRecord late = payment(PaymentStatus.CLOSED, "SUCCESS");
        when(orders.selectById(11L)).thenReturn(closed);
        when(payments.selectLatestByOrderAndUser(11L, 9L)).thenReturn(late);
        when(orders.transition(11L, 3, 7, 3L)).thenReturn(1);
        when(orders.transition(11L, 7, 8, 4L)).thenReturn(1);

        PaymentResultVO result = service.refresh(11L, 9L);

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.REFUNDED.getCode());
        assertThat(result.getPaymentStatus()).isEqualTo(PaymentStatus.REFUNDED.getCode());
        ArgumentCaptor<FundFlow> captured = ArgumentCaptor.forClass(FundFlow.class);
        verify(flows, org.mockito.Mockito.times(2)).insert(captured.capture());
        assertThat(captured.getAllValues())
                .extracting(FundFlow::getType)
                .containsExactly(
                        FundFlowType.PAYMENT.getCode(),
                        FundFlowType.REFUND.getCode());
        assertThat(captured.getAllValues())
                .extracting(FundFlow::getAmount)
                .allSatisfy(amount -> assertThat(amount)
                        .isEqualByComparingTo("1180.00"));
        verifyNoInteractions(users, registrations);
    }

    @Test
    void repeatedRefreshAfterLateRefundDoesNotRepeatLedgersOrBalances() {
        Order refunded = order(OrderStatus.REFUNDED, 5L);
        PaymentRecord payment = payment(PaymentStatus.REFUNDED, "SUCCESS");
        when(orders.selectById(11L)).thenReturn(refunded);
        when(payments.selectLatestByOrderAndUser(11L, 9L)).thenReturn(payment);

        PaymentResultVO result = service.refresh(11L, 9L);

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.REFUNDED.getCode());
        verifyNoInteractions(users, registrations, flows);
        verify(orders, never()).transition(
                anyLong(), any(Integer.class), any(Integer.class), anyLong());
    }

    @Test
    void customPayModeIsForbiddenWhenSimulationControlIsDisabledButDefaultStillSucceeds() {
        DepositSettlementService deposits =
                new DepositSettlementServiceImpl(registrations, users, flows, orders);
        PaymentService disabled = new PaymentServiceImpl(
                orders, payments, users, flows, deposits,
                new SimulatedPaymentGateway(payments), schedules, false);
        when(orders.selectById(11L)).thenReturn(order(OrderStatus.WAIT_PAY, 0L));

        assertThatThrownBy(() ->
                disabled.pay(11L, 9L, PaymentRequest.withMode("PROCESSING")))
                .isInstanceOfSatisfying(BizException.class,
                        error -> assertThat(error.getCode()).isEqualTo(403));
    }

    @Test
    void simulateResultRequiresEnabledControlBuyerOwnershipAndValidMode() {
        Order paying = order(OrderStatus.PAYING, 1L);
        PaymentRecord active = payment(PaymentStatus.PROCESSING, "PROCESSING");
        when(orders.selectById(11L)).thenReturn(paying);
        when(payments.selectControllableByOrderAndUser(11L, 9L))
                .thenReturn(active);
        when(payments.selectLatestByOrderAndUser(11L, 9L)).thenReturn(active);
        when(payments.updateSimulatedResult(
                "PAY-11-A", 11L, 9L, "PROCESSING"))
                .thenReturn(1);

        PaymentResultVO result =
                service.simulateResult(11L, 9L, "processing");

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.PAYING.getCode());
        assertThat(result.getPaymentStatus())
                .isEqualTo(PaymentStatus.PROCESSING.getCode());
        verify(payments).updateSimulatedResult(
                "PAY-11-A", 11L, 9L, "PROCESSING");

        assertThatThrownBy(() -> service.simulateResult(11L, 10L, "SUCCESS"))
                .isInstanceOfSatisfying(BizException.class,
                        error -> assertThat(error.getCode()).isEqualTo(403));
        assertThatThrownBy(() -> service.simulateResult(11L, 9L, "UNKNOWN"))
                .isInstanceOfSatisfying(BizException.class,
                        error -> assertThat(error.getCode()).isEqualTo(400));
    }

    @Test
    void refreshSuccessAfterProtectionExpiryForfeitsThenPerformsLateRefund() {
        Order confirming = order(OrderStatus.PAY_CONFIRMING, 2L);
        confirming.setProtectUntil(LocalDateTime.now().minusSeconds(1));
        PaymentRecord active = payment(PaymentStatus.PROCESSING, "SUCCESS");
        when(orders.selectById(11L)).thenReturn(confirming);
        when(payments.selectLatestByOrderAndUser(11L, 9L)).thenReturn(active);
        when(orders.transition(11L, 5, 3, 2L)).thenReturn(1);
        when(orders.transition(11L, 3, 7, 3L)).thenReturn(1);
        when(orders.transition(11L, 7, 8, 4L)).thenReturn(1);
        when(registrations.selectByItemAndUser(7L, 9L))
                .thenReturn(frozenRegistration());
        when(users.forfeitDeposit(9L, money("80.00"))).thenReturn(1);

        PaymentResultVO result = service.refresh(11L, 9L);

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.REFUNDED.getCode());
        assertThat(result.getPaymentStatus()).isEqualTo(PaymentStatus.REFUNDED.getCode());
        verify(users).forfeitDeposit(9L, money("80.00"));
        verify(users, never()).settleDepositAndTail(anyLong(), any(), any());
        verify(registrations, never()).transitionStatus(
                anyLong(), any(Integer.class),
                eq(RegistrationStatus.OFFSET.getCode()), any(LocalDateTime.class));
    }

    @Test
    void simulationSuccessAfterProtectionExpiryClosesThenRefundsWithoutTailBalanceChange() {
        Order confirming = order(OrderStatus.PAY_CONFIRMING, 2L);
        confirming.setProtectUntil(LocalDateTime.now().minusSeconds(1));
        PaymentRecord active = payment(PaymentStatus.PROCESSING, "PROCESSING");
        when(orders.selectById(11L)).thenReturn(confirming);
        when(orders.selectByIdForUpdate(11L)).thenReturn(confirming);
        when(payments.selectLatestByOrder(11L)).thenReturn(active);
        when(payments.selectControllableByOrderAndUser(11L, 9L))
                .thenReturn(active);
        when(payments.selectLatestByOrderAndUser(11L, 9L)).thenReturn(active);
        when(payments.updateSimulatedResult(
                "PAY-11-A", 11L, 9L, "SUCCESS"))
                .thenReturn(1);
        when(orders.transition(11L, 5, 3, 2L)).thenReturn(1);
        when(orders.transition(11L, 3, 7, 3L)).thenReturn(1);
        when(orders.transition(11L, 7, 8, 4L)).thenReturn(1);
        when(registrations.selectByItemAndUser(7L, 9L))
                .thenReturn(frozenRegistration());
        when(users.forfeitDeposit(9L, money("80.00"))).thenReturn(1);

        PaymentResultVO result = service.simulateResult(11L, 9L, "SUCCESS");

        assertThat(result.getOrderStatus()).isEqualTo(OrderStatus.REFUNDED.getCode());
        verify(users).forfeitDeposit(9L, money("80.00"));
        verify(users, never()).settleDepositAndTail(anyLong(), any(), any());
        ArgumentCaptor<FundFlow> captured = ArgumentCaptor.forClass(FundFlow.class);
        verify(flows, org.mockito.Mockito.times(3)).insert(captured.capture());
        assertThat(captured.getAllValues())
                .extracting(FundFlow::getType)
                .containsExactly(
                        FundFlowType.DEPOSIT_FORFEIT.getCode(),
                        FundFlowType.PAYMENT.getCode(),
                        FundFlowType.REFUND.getCode());
    }

    @Test
    void simulationControlCannotRewriteARefundedAuditRecord() {
        Order refunded = order(OrderStatus.REFUNDED, 5L);
        when(orders.selectById(11L)).thenReturn(refunded);

        assertThatThrownBy(() -> service.simulateResult(11L, 9L, "SUCCESS"))
                .isInstanceOfSatisfying(BizException.class,
                        error -> assertThat(error.getCode()).isEqualTo(404));

        verify(payments, never()).updateSimulatedResult(
                anyString(), anyLong(), anyLong(), anyString());
    }

    @Test
    void simulationControlCannotRewriteAFailedAuditRecord() {
        Order waitPay = order(OrderStatus.WAIT_PAY, 2L);
        when(orders.selectById(11L)).thenReturn(waitPay);

        assertThatThrownBy(() -> service.simulateResult(11L, 9L, "SUCCESS"))
                .isInstanceOfSatisfying(BizException.class,
                        error -> assertThat(error.getCode()).isEqualTo(404));

        verify(payments, never()).updateSimulatedResult(
                anyString(), anyLong(), anyLong(), anyString());
    }

    @Test
    void failedAtomicBalanceSettlementAbortsBeforeDepositAndPaymentLedger() {
        Order waitPay = order(OrderStatus.WAIT_PAY, 0L);
        when(orders.selectById(11L)).thenReturn(waitPay);
        when(orders.transition(11L, 1, 4, 0L)).thenReturn(1);
        when(orders.transition(11L, 4, 2, 1L)).thenReturn(1);
        when(users.settleDepositAndTail(
                9L, money("80.00"), money("1180.00"))).thenReturn(0);

        assertThatThrownBy(() ->
                service.pay(11L, 9L, PaymentRequest.withMode("SUCCESS")))
                .isInstanceOf(BizException.class);

        verifyNoInteractions(registrations, flows);
        verify(payments, never()).transitionStatus(
                anyString(), eq(PaymentStatus.PROCESSING.getCode()),
                eq(PaymentStatus.SUCCESS.getCode()), any(LocalDateTime.class));
    }

    @Test
    void newlyCreatedSettlementOrderSchedulesItsFixedFifteenMinuteDeadline() {
        AuctionItem sold = new AuctionItem();
        sold.setId(7L);
        sold.setMerchantId(3L);
        sold.setWinnerId(9L);
        sold.setCurrentPrice(money("1260.00"));
        sold.setStatus(4);
        AuctionRegistration winner = frozenRegistration();
        LocalDateTime settledAt = DEADLINE.minusMinutes(15);
        when(orders.insert(any(Order.class))).thenAnswer(invocation -> {
            Order inserted = invocation.getArgument(0);
            inserted.setId(11L);
            return 1;
        });

        Order created = new OrderServiceImpl(orders, schedules)
                .createSettlementOrder(sold, winner, settledAt);

        assertThat(created.getPayDeadline()).isEqualTo(DEADLINE);
        verify(schedules).scheduleDeadline(11L, DEADLINE);
    }

    private Order order(OrderStatus status, long version) {
        Order order = new Order();
        order.setId(11L);
        order.setItemId(7L);
        order.setBuyerId(9L);
        order.setSellerId(3L);
        order.setFinalPrice(money("1260.00"));
        order.setDepositAmount(money("80.00"));
        order.setPayableAmount(money("1180.00"));
        order.setStatus(status.getCode());
        order.setPayDeadline(DEADLINE);
        order.setProtectUntil(PROTECT_UNTIL);
        order.setVersion(version);
        return order;
    }

    private PaymentRecord payment(PaymentStatus status, String simulatedResult) {
        PaymentRecord payment = new PaymentRecord();
        payment.setId(501L);
        payment.setPayNo("PAY-11-A");
        payment.setOrderId(11L);
        payment.setUserId(9L);
        payment.setAmount(money("1180.00"));
        payment.setChannel("SIMULATED");
        payment.setStatus(status.getCode());
        payment.setSimulatedResult(simulatedResult);
        payment.setRequestedAt(DEADLINE.minusMinutes(1));
        return payment;
    }

    private AuctionRegistration frozenRegistration() {
        AuctionRegistration registration = new AuctionRegistration();
        registration.setId(101L);
        registration.setItemId(7L);
        registration.setUserId(9L);
        registration.setDepositAmount(money("80.00"));
        registration.setStatus(RegistrationStatus.FROZEN.getCode());
        return registration;
    }

    private BigDecimal money(String value) {
        return new BigDecimal(value);
    }
}
