package com.dy.liveauction.service.payment.impl;

import com.dy.liveauction.common.enums.FundFlowStatus;
import com.dy.liveauction.common.enums.FundFlowType;
import com.dy.liveauction.common.enums.OrderStatus;
import com.dy.liveauction.common.enums.PaymentStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.FundFlow;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.entity.PaymentRecord;
import com.dy.liveauction.dao.mapper.FundFlowMapper;
import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.dao.mapper.PaymentRecordMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.fund.DepositSettlementService;
import com.dy.liveauction.service.payment.PaymentService;
import com.dy.liveauction.service.payment.dto.PaymentRequest;
import com.dy.liveauction.service.payment.dto.PaymentResultVO;
import com.dy.liveauction.service.payment.gateway.SimulatedPaymentGateway;
import com.dy.liveauction.service.payment.gateway.SimulatedPaymentGateway.GatewayResult;
import com.dy.liveauction.service.payment.scheduler.PaymentScheduleQueue;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;

@Slf4j
@Service
public class PaymentServiceImpl implements PaymentService {

    private final OrderMapper orderMapper;
    private final PaymentRecordMapper paymentRecordMapper;
    private final UserMapper userMapper;
    private final FundFlowMapper fundFlowMapper;
    private final DepositSettlementService depositSettlementService;
    private final SimulatedPaymentGateway gateway;
    private final PaymentScheduleQueue scheduleQueue;
    private final boolean simulationControlEnabled;

    public PaymentServiceImpl(
            OrderMapper orderMapper,
            PaymentRecordMapper paymentRecordMapper,
            UserMapper userMapper,
            FundFlowMapper fundFlowMapper,
            DepositSettlementService depositSettlementService,
            SimulatedPaymentGateway gateway,
            PaymentScheduleQueue scheduleQueue,
            @Value("${auction.payment.simulation-control-enabled:false}")
            boolean simulationControlEnabled) {
        this.orderMapper = orderMapper;
        this.paymentRecordMapper = paymentRecordMapper;
        this.userMapper = userMapper;
        this.fundFlowMapper = fundFlowMapper;
        this.depositSettlementService = depositSettlementService;
        this.gateway = gateway;
        this.scheduleQueue = scheduleQueue;
        this.simulationControlEnabled = simulationControlEnabled;
    }

    @Override
    @Transactional
    public PaymentResultVO pay(
            Long orderId, Long buyerId, PaymentRequest request) {
        Order order = requireOwnedOrder(orderId, buyerId);
        if (!hasStatus(order, OrderStatus.WAIT_PAY)) {
            return result(order, resultRecord(orderId, buyerId));
        }
        LocalDateTime now = LocalDateTime.now();
        if (deadlineReached(order, now)) {
            if (closeAndForfeit(
                    order, OrderStatus.WAIT_PAY, null, now)) {
                return result(order, resultRecord(orderId, buyerId));
            }
            return resultFromReload(orderId, buyerId);
        }
        GatewayResult requestedResult = requestedResult(request);

        long version = requireVersion(order);
        if (orderMapper.transition(
                orderId, OrderStatus.WAIT_PAY.getCode(),
                OrderStatus.PAYING.getCode(), version) != 1) {
            return resultFromReload(orderId, buyerId);
        }
        moveLocal(order, OrderStatus.PAYING, version + 1);

        PaymentRecord record = new PaymentRecord();
        record.setPayNo(newPayNo(orderId));
        record.setOrderId(orderId);
        record.setUserId(buyerId);
        record.setAmount(order.getPayableAmount());
        record.setChannel("SIMULATED");
        record.setStatus(PaymentStatus.PROCESSING.getCode());
        record.setSimulatedResult(requestedResult.name());
        record.setRequestedAt(now);
        requireRow(paymentRecordMapper.insert(record),
                "Payment record was not created");

        GatewayResult gatewayResult = gateway.pay(record);
        if (gatewayResult == GatewayResult.SUCCESS) {
            return completeSuccess(order, record, now);
        }
        if (gatewayResult == GatewayResult.FAILED) {
            return failImmediate(order, record, now);
        }
        return result(order, record);
    }

    @Override
    @Transactional
    public PaymentResultVO refresh(Long orderId, Long buyerId) {
        Order order = requireOwnedOrder(orderId, buyerId);
        LocalDateTime now = LocalDateTime.now();
        if ((hasStatus(order, OrderStatus.WAIT_PAY)
                || hasStatus(order, OrderStatus.PAYING))
                && deadlineReached(order, now)) {
            handleDeadline(orderId, now);
            return resultFromReload(orderId, buyerId);
        }
        PaymentRecord record =
                paymentRecordMapper.selectLatestByOrderAndUser(orderId, buyerId);
        if (record == null) {
            return result(order, null);
        }
        if (hasStatus(order, OrderStatus.PAID)
                || hasStatus(order, OrderStatus.REFUNDED)
                || hasStatus(order, OrderStatus.REFUNDING)) {
            return result(order, record);
        }

        if (hasStatus(order, OrderStatus.PAY_CONFIRMING)
                && protectionReached(order, now)) {
            if (!closeAndForfeit(
                    order, OrderStatus.PAY_CONFIRMING, record, now)) {
                return resultFromReload(orderId, buyerId);
            }
            return gateway.refresh(record) == GatewayResult.SUCCESS
                    ? refundLateSuccess(order, record, now)
                    : result(order, record);
        }
        GatewayResult gatewayResult = gateway.refresh(record);
        if (hasStatus(order, OrderStatus.CLOSED)) {
            return gatewayResult == GatewayResult.SUCCESS
                    ? refundLateSuccess(order, record, now)
                    : result(order, record);
        }
        if (gatewayResult == GatewayResult.SUCCESS
                && (hasStatus(order, OrderStatus.PAYING)
                || hasStatus(order, OrderStatus.PAY_CONFIRMING))) {
            return completeSuccess(order, record, now);
        }
        if (gatewayResult == GatewayResult.FAILED
                && hasStatus(order, OrderStatus.PAYING)) {
            return failImmediate(order, record, now);
        }
        if (gatewayResult == GatewayResult.FAILED
                && hasStatus(order, OrderStatus.PAY_CONFIRMING)
                && statusOf(record) == PaymentStatus.PROCESSING) {
            transitionPayment(
                    record, PaymentStatus.FAILED, now);
        }
        return result(order, record);
    }

    @Override
    @Transactional
    public void handleDeadline(Long orderId, LocalDateTime now) {
        Order order = requireOrder(orderId);
        if (order.getPayDeadline() != null && now.isBefore(order.getPayDeadline())) {
            return;
        }
        if (hasStatus(order, OrderStatus.WAIT_PAY)) {
            PaymentRecord active = paymentRecordMapper.selectActiveByOrder(orderId);
            if (active == null) {
                closeAndForfeit(
                        order, OrderStatus.WAIT_PAY, null, now);
                return;
            }
            enterProtection(order, active, now);
            return;
        }
        if (hasStatus(order, OrderStatus.PAYING)) {
            PaymentRecord active = paymentRecordMapper.selectActiveByOrder(orderId);
            if (active == null) {
                active = paymentRecordMapper.selectLatestByOrder(orderId);
            }
            enterProtection(order, active, now);
        }
    }

    @Override
    @Transactional
    public void handleProtectionEnd(Long orderId, LocalDateTime now) {
        Order order = requireOrder(orderId);
        if (!hasStatus(order, OrderStatus.PAY_CONFIRMING)
                || (order.getProtectUntil() != null
                && now.isBefore(order.getProtectUntil()))) {
            return;
        }
        PaymentRecord record = paymentRecordMapper.selectLatestByOrder(orderId);
        if (record != null && gateway.refresh(record) == GatewayResult.SUCCESS) {
            completeSuccess(order, record, now);
            return;
        }
        closeAndForfeit(
                order, OrderStatus.PAY_CONFIRMING, record, now);
    }

    @Override
    @Transactional
    public PaymentResultVO simulateResult(
            Long orderId, Long buyerId, String result) {
        if (!simulationControlEnabled) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        GatewayResult gatewayResult = parseControlResult(result);
        Order order = requireOwnedOrder(orderId, buyerId);
        LocalDateTime now = LocalDateTime.now();
        if ((hasStatus(order, OrderStatus.WAIT_PAY)
                || hasStatus(order, OrderStatus.PAYING))
                && deadlineReached(order, now)) {
            handleDeadline(orderId, now);
            order = requireOwnedCurrentOrder(orderId, buyerId);
        }
        if (hasStatus(order, OrderStatus.PAY_CONFIRMING)
                && protectionReached(order, now)) {
            PaymentRecord expiring =
                    paymentRecordMapper.selectLatestByOrder(orderId);
            if (!closeAndForfeit(
                    order, OrderStatus.PAY_CONFIRMING, expiring, now)) {
                order = requireOwnedCurrentOrder(orderId, buyerId);
            }
        }
        PaymentRecord record =
                paymentRecordMapper.selectControllableByOrderAndUser(
                        orderId, buyerId);
        if (record == null) {
            throw new BizException(404, "Payment record not found");
        }
        gateway.setResult(record, gatewayResult);
        return refresh(orderId, buyerId);
    }

    private void enterProtection(
            Order order, PaymentRecord record, LocalDateTime now) {
        OrderStatus current = statusOf(order);
        long version = requireVersion(order);
        if (orderMapper.transition(
                order.getId(), current.getCode(),
                OrderStatus.PAY_CONFIRMING.getCode(), version) != 1) {
            orderMapper.selectByIdForUpdate(order.getId());
            return;
        }
        moveLocal(order, OrderStatus.PAY_CONFIRMING, version + 1);
        afterCommit(() -> scheduleQueue.scheduleConfirmation(
                order.getId(), order.getProtectUntil()));
        if (record == null) {
            return;
        }
        GatewayResult result = gateway.refresh(record);
        if (result == GatewayResult.SUCCESS) {
            completeSuccess(order, record, now);
        } else if (result == GatewayResult.FAILED
                && statusOf(record) == PaymentStatus.PROCESSING) {
            transitionPayment(record, PaymentStatus.FAILED, now);
        }
    }

    private PaymentResultVO completeSuccess(
            Order order, PaymentRecord record, LocalDateTime now) {
        OrderStatus current = statusOf(order);
        if (current != OrderStatus.PAYING
                && current != OrderStatus.PAY_CONFIRMING) {
            return resultFromReload(order.getId(), order.getBuyerId());
        }
        long version = requireVersion(order);
        if (orderMapper.transition(
                order.getId(), current.getCode(),
                OrderStatus.PAID.getCode(), version) != 1) {
            return resultFromReload(order.getId(), order.getBuyerId());
        }
        if (userMapper.settleDepositAndTail(
                order.getBuyerId(),
                order.getDepositAmount(),
                order.getPayableAmount()) != 1) {
            throw new BizException(ErrorCode.BALANCE_INSUFFICIENT);
        }
        depositSettlementService.offsetWinner(order.getId());
        transitionPayment(record, PaymentStatus.SUCCESS, now);
        requireRow(fundFlowMapper.insert(paymentFlow(
                order, record.getPayNo(), FundFlowType.PAYMENT)),
                "Payment ledger was not written");
        moveLocal(order, OrderStatus.PAID, version + 1);
        afterCommit(() -> scheduleQueue.clear(order.getId()));
        return result(order, record);
    }

    private PaymentResultVO failImmediate(
            Order order, PaymentRecord record, LocalDateTime now) {
        long version = requireVersion(order);
        if (orderMapper.transition(
                order.getId(), OrderStatus.PAYING.getCode(),
                OrderStatus.WAIT_PAY.getCode(), version) != 1) {
            return resultFromReload(order.getId(), order.getBuyerId());
        }
        transitionPayment(record, PaymentStatus.FAILED, now);
        moveLocal(order, OrderStatus.WAIT_PAY, version + 1);
        return result(order, record);
    }

    private boolean closeAndForfeit(
            Order order,
            OrderStatus expectedStatus,
            PaymentRecord record,
            LocalDateTime now) {
        long version = requireVersion(order);
        if (orderMapper.transition(
                order.getId(), expectedStatus.getCode(),
                OrderStatus.CLOSED.getCode(), version) != 1) {
            orderMapper.selectByIdForUpdate(order.getId());
            return false;
        }
        depositSettlementService.forfeitWinner(order.getId());
        if (record != null && statusOf(record) != PaymentStatus.CLOSED) {
            transitionPayment(record, PaymentStatus.CLOSED, now);
        }
        moveLocal(order, OrderStatus.CLOSED, version + 1);
        afterCommit(() -> scheduleQueue.clear(order.getId()));
        return true;
    }

    private PaymentResultVO refundLateSuccess(
            Order order, PaymentRecord record, LocalDateTime now) {
        long version = requireVersion(order);
        if (orderMapper.transition(
                order.getId(), OrderStatus.CLOSED.getCode(),
                OrderStatus.REFUNDING.getCode(), version) != 1) {
            return resultFromReload(order.getId(), order.getBuyerId());
        }
        if (orderMapper.transition(
                order.getId(), OrderStatus.REFUNDING.getCode(),
                OrderStatus.REFUNDED.getCode(), version + 1) != 1) {
            throw new BizException(409, "Late payment refund state changed");
        }
        transitionPayment(record, PaymentStatus.SUCCESS_LATE, now);
        transitionPayment(record, PaymentStatus.REFUNDING, now);
        requireRow(fundFlowMapper.insert(paymentFlow(
                order, record.getPayNo(), FundFlowType.PAYMENT)),
                "Late payment ledger was not written");
        requireRow(fundFlowMapper.insert(paymentFlow(
                order, record.getPayNo(), FundFlowType.REFUND)),
                "Late refund ledger was not written");
        transitionPayment(record, PaymentStatus.REFUNDED, now);
        moveLocal(order, OrderStatus.REFUNDED, version + 2);
        afterCommit(() -> scheduleQueue.clear(order.getId()));
        return result(order, record);
    }

    private FundFlow paymentFlow(
            Order order, String payNo, FundFlowType type) {
        String bizNo = type.name() + ":" + payNo;
        FundFlow flow = new FundFlow();
        flow.setFlowNo(bizNo);
        flow.setBizNo(bizNo);
        flow.setOrderId(order.getId());
        flow.setItemId(order.getItemId());
        flow.setUserId(order.getBuyerId());
        flow.setAmount(order.getPayableAmount());
        flow.setType(type.getCode());
        flow.setStatus(FundFlowStatus.SUCCESS.getCode());
        return flow;
    }

    private void transitionPayment(
            PaymentRecord record, PaymentStatus target, LocalDateTime now) {
        PaymentStatus current = statusOf(record);
        if (current == target) {
            return;
        }
        requireRow(paymentRecordMapper.transitionStatus(
                record.getPayNo(), current.getCode(), target.getCode(), now),
                "Payment record state changed");
        record.setStatus(target.getCode());
        if (target == PaymentStatus.SUCCESS
                || target == PaymentStatus.SUCCESS_LATE) {
            record.setPaidAt(now);
        }
        if (target == PaymentStatus.FAILED
                || target == PaymentStatus.CLOSED) {
            record.setClosedAt(now);
        }
    }

    private PaymentRecord resultRecord(Long orderId, Long buyerId) {
        PaymentRecord active = paymentRecordMapper.selectActiveByOrder(orderId);
        return active != null
                ? active
                : paymentRecordMapper.selectLatestByOrderAndUser(orderId, buyerId);
    }

    private PaymentResultVO resultFromReload(Long orderId, Long buyerId) {
        Order reloaded = requireOwnedCurrentOrder(orderId, buyerId);
        PaymentRecord active =
                paymentRecordMapper.selectActiveByOrderForUpdate(orderId);
        PaymentRecord current = active != null
                ? active
                : paymentRecordMapper.selectLatestByOrderAndUserForUpdate(
                        orderId, buyerId);
        return result(reloaded, current);
    }

    private Order requireOwnedCurrentOrder(Long orderId, Long buyerId) {
        Order reloaded = orderMapper.selectByIdForUpdate(orderId);
        if (reloaded == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        if (buyerId == null || !buyerId.equals(reloaded.getBuyerId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        return reloaded;
    }

    private PaymentResultVO result(Order order, PaymentRecord record) {
        return PaymentResultVO.builder()
                .orderId(order.getId())
                .payNo(record == null ? null : record.getPayNo())
                .orderStatus(order.getStatus())
                .paymentStatus(record == null ? null : record.getStatus())
                .amount(order.getPayableAmount())
                .payDeadline(order.getPayDeadline())
                .protectUntil(order.getProtectUntil())
                .build();
    }

    private GatewayResult requestedResult(PaymentRequest request) {
        String mode = request == null ? null : request.getMode();
        if (mode == null || mode.isBlank()) {
            return GatewayResult.SUCCESS;
        }
        if (!simulationControlEnabled) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        return parseControlResult(mode);
    }

    private GatewayResult parseControlResult(String value) {
        if (value == null || value.isBlank()) {
            throw new BizException(ErrorCode.PARAM_ERROR);
        }
        try {
            return GatewayResult.valueOf(
                    value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            throw new BizException(
                    ErrorCode.PARAM_ERROR.getCode(),
                    "Unsupported payment simulation result");
        }
    }

    private Order requireOwnedOrder(Long orderId, Long buyerId) {
        Order order = requireOrder(orderId);
        if (buyerId == null || !buyerId.equals(order.getBuyerId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        return order;
    }

    private Order requireOrder(Long orderId) {
        Order order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        return order;
    }

    private OrderStatus statusOf(Order order) {
        OrderStatus status = order.getStatus() == null
                ? null : OrderStatus.fromCode(order.getStatus());
        if (status == null) {
            throw new BizException(500, "Invalid order status");
        }
        return status;
    }

    private PaymentStatus statusOf(PaymentRecord record) {
        PaymentStatus status = record.getStatus() == null
                ? null : PaymentStatus.fromCode(record.getStatus());
        if (status == null) {
            throw new BizException(500, "Invalid payment status");
        }
        return status;
    }

    private boolean hasStatus(Order order, OrderStatus status) {
        return order.getStatus() != null
                && order.getStatus() == status.getCode();
    }

    private boolean deadlineReached(Order order, LocalDateTime now) {
        return order.getPayDeadline() != null
                && !now.isBefore(order.getPayDeadline());
    }

    private boolean protectionReached(Order order, LocalDateTime now) {
        return order.getProtectUntil() != null
                && !now.isBefore(order.getProtectUntil());
    }

    private long requireVersion(Order order) {
        if (order.getVersion() == null) {
            throw new BizException(500, "Missing order version");
        }
        return order.getVersion();
    }

    private void moveLocal(Order order, OrderStatus target, long version) {
        order.setStatus(target.getCode());
        order.setVersion(version);
    }

    private String newPayNo(Long orderId) {
        return "PAY-" + orderId + "-"
                + UUID.randomUUID().toString().replace("-", "");
    }

    private void requireRow(int affected, String message) {
        if (affected != 1) {
            throw new BizException(409, message);
        }
    }

    private void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            runScheduleAction(action);
                        }
                    });
        } else {
            runScheduleAction(action);
        }
    }

    private void runScheduleAction(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException error) {
            log.error("Payment schedule synchronization failed", error);
        }
    }
}
