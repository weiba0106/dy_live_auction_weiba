package com.dy.liveauction.service.payment;

import com.dy.liveauction.common.enums.FundFlowType;
import com.dy.liveauction.common.enums.OrderStatus;
import com.dy.liveauction.common.enums.PaymentStatus;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.dao.entity.AuctionRegistration;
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
import com.dy.liveauction.service.payment.gateway.SimulatedPaymentGateway;
import com.dy.liveauction.service.payment.impl.PaymentServiceImpl;
import com.dy.liveauction.service.payment.scheduler.PaymentScheduleQueue;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Service-level concurrency contract for the order status/version CAS.
 *
 * <p>This test deliberately replaces only the external MySQL/Redis boundaries
 * with thread-safe in-memory state. It proves that {@link PaymentServiceImpl}
 * performs deposit settlement only after winning the order CAS; it is not a
 * substitute for a real MySQL transaction/isolation integration test.</p>
 */
class PaymentRaceIT {

    private static final long ORDER_ID = 11L;
    private static final long ITEM_ID = 7L;
    private static final long BUYER_ID = 9L;
    private static final LocalDateTime PROTECT_UNTIL =
            LocalDateTime.of(2099, 7, 28, 12, 0);

    @Test
    void paymentSuccessAndProtectionCloseHaveOneTerminalDepositWinner()
            throws Exception {
        for (int attempt = 0; attempt < 25; attempt++) {
            RaceFixture fixture = new RaceFixture();
            fixture.runRace();

            int terminalStatus = fixture.currentOrder().getStatus();
            List<FundFlow> depositFlows = fixture.terminalDepositFundFlows();
            assertThat(terminalStatus)
                    .isIn(OrderStatus.PAID.getCode(), OrderStatus.CLOSED.getCode());
            assertThat(depositFlows).hasSize(1);
            assertThat(depositFlows)
                    .extracting(FundFlow::getType)
                    .doesNotContainSequence(
                            FundFlowType.DEPOSIT_OFFSET.getCode(),
                            FundFlowType.DEPOSIT_FORFEIT.getCode())
                    .doesNotContainSequence(
                            FundFlowType.DEPOSIT_FORFEIT.getCode(),
                            FundFlowType.DEPOSIT_OFFSET.getCode());
            if (terminalStatus == OrderStatus.PAID.getCode()) {
                assertThat(depositFlows)
                        .extracting(FundFlow::getType)
                        .containsExactly(FundFlowType.DEPOSIT_OFFSET.getCode());
                assertThat(fixture.fundFlows())
                        .extracting(FundFlow::getType)
                        .containsExactly(
                                FundFlowType.DEPOSIT_OFFSET.getCode(),
                                FundFlowType.PAYMENT.getCode());
                assertThat(fixture.registrationStatus())
                        .isEqualTo(RegistrationStatus.OFFSET.getCode());
                assertThat(fixture.availableBalance())
                        .isEqualByComparingTo("820.00");
            } else {
                assertThat(depositFlows)
                        .extracting(FundFlow::getType)
                        .containsExactly(FundFlowType.DEPOSIT_FORFEIT.getCode());
                assertThat(fixture.fundFlows())
                        .extracting(FundFlow::getType)
                        .containsExactly(FundFlowType.DEPOSIT_FORFEIT.getCode());
                assertThat(fixture.registrationStatus())
                        .isEqualTo(RegistrationStatus.FORFEITED.getCode());
                assertThat(fixture.availableBalance())
                        .isEqualByComparingTo("2000.00");
            }
            assertThat(fixture.frozenBalance()).isEqualByComparingTo("0.00");
        }
    }

    private static final class RaceFixture {

        private final AtomicReference<Order> order =
                new AtomicReference<>(order(OrderStatus.PAY_CONFIRMING, 2L));
        private final AtomicReference<Integer> paymentStatus =
                new AtomicReference<>(PaymentStatus.PROCESSING.getCode());
        private final AtomicReference<Integer> registrationStatus =
                new AtomicReference<>(RegistrationStatus.FROZEN.getCode());
        private final AtomicReference<BigDecimal> availableBalance =
                new AtomicReference<>(money("2000.00"));
        private final AtomicReference<BigDecimal> frozenBalance =
                new AtomicReference<>(money("80.00"));
        private final List<FundFlow> fundFlows =
                Collections.synchronizedList(new ArrayList<>());
        private final Set<String> ledgerKeys = ConcurrentHashMap.newKeySet();
        private final CountDownLatch readsReady = new CountDownLatch(2);
        private final CountDownLatch releaseReads = new CountDownLatch(1);
        private final AtomicInteger initialReads = new AtomicInteger();

        private final OrderMapper orders = mock(OrderMapper.class);
        private final PaymentRecordMapper payments =
                mock(PaymentRecordMapper.class);
        private final AuctionRegistrationMapper registrations =
                mock(AuctionRegistrationMapper.class);
        private final UserMapper users = mock(UserMapper.class);
        private final FundFlowMapper flows = mock(FundFlowMapper.class);
        private final PaymentScheduleQueue schedules =
                mock(PaymentScheduleQueue.class);
        private final DepositSettlementService deposits =
                new DepositSettlementServiceImpl(
                        registrations, users, flows, orders);
        private final PaymentService service;

        private RaceFixture() throws Exception {
            when(orders.selectById(ORDER_ID)).thenAnswer(invocation -> {
                Order snapshot = copy(order.get());
                if (initialReads.incrementAndGet() <= 2) {
                    readsReady.countDown();
                    if (!releaseReads.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("race start timed out");
                    }
                }
                return snapshot;
            });
            when(orders.selectByIdForUpdate(ORDER_ID))
                    .thenAnswer(invocation -> copy(order.get()));

            when(orders.transition(anyLong(), anyInt(), anyInt(), anyLong()))
                    .thenAnswer(invocation -> {
                        int from = invocation.getArgument(1);
                        int to = invocation.getArgument(2);
                        long version = invocation.getArgument(3);
                        synchronized (order) {
                            Order current = order.get();
                            if (current.getStatus() != from
                                    || current.getVersion() != version) {
                                return 0;
                            }
                            order.set(order(status(to), version + 1));
                            return 1;
                        }
                    });

            when(payments.selectLatestByOrder(ORDER_ID))
                    .thenAnswer(invocation -> paymentForCurrentThread());
            when(payments.selectLatestByOrderAndUser(ORDER_ID, BUYER_ID))
                    .thenAnswer(invocation -> paymentForCurrentThread());
            when(payments.selectActiveByOrderForUpdate(ORDER_ID))
                    .thenAnswer(invocation -> activePayment());
            when(payments.selectLatestByOrderAndUserForUpdate(
                    ORDER_ID, BUYER_ID))
                    .thenAnswer(invocation -> paymentForCurrentThread());
            when(payments.transitionStatus(
                    any(), anyInt(), anyInt(), any(LocalDateTime.class)))
                    .thenAnswer(invocation -> {
                        int from = invocation.getArgument(1);
                        int to = invocation.getArgument(2);
                        return paymentStatus.compareAndSet(from, to) ? 1 : 0;
                    });
            when(registrations.selectByItemAndUser(ITEM_ID, BUYER_ID))
                    .thenAnswer(invocation -> registration());
            when(registrations.transitionStatus(
                    anyLong(), anyInt(), anyInt(), any(LocalDateTime.class)))
                    .thenAnswer(invocation -> {
                        int from = invocation.getArgument(1);
                        int to = invocation.getArgument(2);
                        return registrationStatus.compareAndSet(from, to)
                                ? 1
                                : 0;
                    });
            when(users.settleDepositAndTail(
                    BUYER_ID, money("80.00"), money("1180.00")))
                    .thenAnswer(invocation -> settleDepositAndTail());
            when(users.forfeitDeposit(BUYER_ID, money("80.00")))
                    .thenAnswer(invocation -> forfeitDeposit());
            when(flows.insert(any(FundFlow.class))).thenAnswer(invocation -> {
                FundFlow flow = invocation.getArgument(0);
                String key = flow.getBizNo() + "|" + flow.getType();
                if (!ledgerKeys.add(key)) {
                    return 0;
                }
                fundFlows.add(flow);
                return 1;
            });

            service = new PaymentServiceImpl(
                    orders,
                    payments,
                    users,
                    flows,
                    deposits,
                    new SimulatedPaymentGateway(payments),
                    schedules,
                    true);
        }

        private void runRace() throws Exception {
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                Future<?> success = executor.submit(() -> {
                    Thread.currentThread().setName("payment-success");
                    service.refresh(ORDER_ID, BUYER_ID);
                });
                Future<?> timeout = executor.submit(() -> {
                    Thread.currentThread().setName("protection-close");
                    service.handleProtectionEnd(ORDER_ID, PROTECT_UNTIL);
                });
                if (!readsReady.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("both service calls did not read");
                }
                releaseReads.countDown();
                success.get(5, TimeUnit.SECONDS);
                timeout.get(5, TimeUnit.SECONDS);
            } finally {
                executor.shutdownNow();
                executor.awaitTermination(5, TimeUnit.SECONDS);
            }
        }

        private Order currentOrder() {
            return copy(order.get());
        }

        private List<FundFlow> terminalDepositFundFlows() {
            return fundFlows().stream()
                    .filter(flow ->
                            flow.getType() == FundFlowType.DEPOSIT_OFFSET.getCode()
                                    || flow.getType()
                                    == FundFlowType.DEPOSIT_FORFEIT.getCode())
                    .toList();
        }

        private List<FundFlow> fundFlows() {
            return List.copyOf(fundFlows);
        }

        private int registrationStatus() {
            return registrationStatus.get();
        }

        private BigDecimal availableBalance() {
            return availableBalance.get();
        }

        private BigDecimal frozenBalance() {
            return frozenBalance.get();
        }

        private int settleDepositAndTail() {
            synchronized (users) {
                BigDecimal payable = money("1180.00");
                BigDecimal deposit = money("80.00");
                if (availableBalance.get().compareTo(payable) < 0
                        || frozenBalance.get().compareTo(deposit) < 0) {
                    return 0;
                }
                availableBalance.set(availableBalance.get().subtract(payable));
                frozenBalance.set(frozenBalance.get().subtract(deposit));
                return 1;
            }
        }

        private int forfeitDeposit() {
            synchronized (users) {
                BigDecimal deposit = money("80.00");
                if (frozenBalance.get().compareTo(deposit) < 0) {
                    return 0;
                }
                frozenBalance.set(frozenBalance.get().subtract(deposit));
                return 1;
            }
        }

        private AuctionRegistration registration() {
            AuctionRegistration value = new AuctionRegistration();
            value.setId(101L);
            value.setItemId(ITEM_ID);
            value.setUserId(BUYER_ID);
            value.setDepositAmount(money("80.00"));
            value.setStatus(registrationStatus.get());
            return value;
        }

        private PaymentRecord activePayment() {
            return paymentStatus.get() == PaymentStatus.PROCESSING.getCode()
                    ? paymentForCurrentThread()
                    : null;
        }

        private PaymentRecord paymentForCurrentThread() {
            PaymentRecord record = new PaymentRecord();
            record.setId(501L);
            record.setPayNo("PAY-11-RACE");
            record.setOrderId(ORDER_ID);
            record.setUserId(BUYER_ID);
            record.setAmount(money("1180.00"));
            record.setStatus(paymentStatus.get());
            record.setSimulatedResult(
                    Thread.currentThread().getName().equals("payment-success")
                            ? "SUCCESS"
                            : "PROCESSING");
            return record;
        }
    }

    private static Order order(OrderStatus status, long version) {
        Order value = new Order();
        value.setId(ORDER_ID);
        value.setItemId(ITEM_ID);
        value.setBuyerId(BUYER_ID);
        value.setFinalPrice(money("1260.00"));
        value.setDepositAmount(money("80.00"));
        value.setPayableAmount(money("1180.00"));
        value.setStatus(status.getCode());
        value.setPayDeadline(PROTECT_UNTIL.minusMinutes(3));
        value.setProtectUntil(PROTECT_UNTIL);
        value.setVersion(version);
        return value;
    }

    private static Order order(int status, long version) {
        return order(status(status), version);
    }

    private static OrderStatus status(int code) {
        for (OrderStatus candidate : OrderStatus.values()) {
            if (candidate.getCode() == code) {
                return candidate;
            }
        }
        throw new IllegalArgumentException("unknown order status " + code);
    }

    private static Order copy(Order source) {
        return order(status(source.getStatus()), source.getVersion());
    }

    private static BigDecimal money(String value) {
        return new BigDecimal(value);
    }
}
