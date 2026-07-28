package com.dy.liveauction.service.payment;

import com.dy.liveauction.common.enums.OrderStatus;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.service.payment.scheduler.PaymentScheduleQueue;
import com.dy.liveauction.service.payment.scheduler.PaymentTimeoutScheduler;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PaymentTimeoutSchedulerTest {

    private final PaymentService payments = mock(PaymentService.class);
    private final PaymentScheduleQueue schedules = mock(PaymentScheduleQueue.class);
    private final OrderMapper orders = mock(OrderMapper.class);
    private final PaymentTimeoutScheduler scheduler =
            new PaymentTimeoutScheduler(payments, schedules, orders, 100);

    @Test
    void redisDueItemsUseTheSameServiceAndOneFailureDoesNotBlockTheNextItem() {
        when(schedules.claimDueDeadlines(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(11L, 12L));
        when(schedules.claimDueConfirmations(any(LocalDateTime.class), eq(98)))
                .thenReturn(List.of());
        org.mockito.Mockito.doThrow(new IllegalStateException("mysql unavailable"))
                .when(payments).handleDeadline(eq(11L), any(LocalDateTime.class));

        scheduler.processRedisDuePayments();

        verify(payments).handleDeadline(eq(12L), any(LocalDateTime.class));
        verify(schedules, never()).removeDeadline(11L);
        verify(schedules).removeDeadline(12L);
    }

    @Test
    void redisDeadlineAndConfirmationShareOneFixedBatchBudget() {
        when(schedules.claimDueDeadlines(any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(11L, 12L));
        when(schedules.claimDueConfirmations(any(LocalDateTime.class), eq(98)))
                .thenReturn(List.of(21L));

        scheduler.processRedisDuePayments();

        verify(payments).handleDeadline(eq(11L), any(LocalDateTime.class));
        verify(payments).handleDeadline(eq(12L), any(LocalDateTime.class));
        verify(payments).handleProtectionEnd(eq(21L), any(LocalDateTime.class));
        verify(schedules).removeDeadline(11L);
        verify(schedules).removeDeadline(12L);
        verify(schedules).removeConfirmation(21L);
        verify(schedules, never()).removeConfirmation(11L);
        verify(schedules, never()).removeConfirmation(12L);
    }

    @Test
    void mysqlRecoveryUsesAtMostOneHundredCandidatesAndRoutesByOrderState() {
        Order deadline = candidate(31L, OrderStatus.WAIT_PAY);
        Order protection = candidate(32L, OrderStatus.PAY_CONFIRMING);
        when(orders.selectPaymentRecoveryCandidates(
                any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(deadline, protection));

        scheduler.recoverPaymentsFromDatabase();

        verify(payments).handleDeadline(eq(31L), any(LocalDateTime.class));
        verify(payments).handleProtectionEnd(eq(32L), any(LocalDateTime.class));
    }

    @Test
    void mysqlRecoveryFailureIsIsolatedPerOrder() {
        Order first = candidate(31L, OrderStatus.PAYING);
        Order second = candidate(32L, OrderStatus.WAIT_PAY);
        when(orders.selectPaymentRecoveryCandidates(
                any(LocalDateTime.class), eq(100)))
                .thenReturn(List.of(first, second));
        org.mockito.Mockito.doThrow(new IllegalStateException("row locked"))
                .when(payments).handleDeadline(eq(31L), any(LocalDateTime.class));

        scheduler.recoverPaymentsFromDatabase();

        verify(payments).handleDeadline(eq(32L), any(LocalDateTime.class));
    }

    private Order candidate(Long id, OrderStatus status) {
        Order order = new Order();
        order.setId(id);
        order.setStatus(status.getCode());
        return order;
    }
}
