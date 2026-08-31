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

/**
 * 支付服务实现 — 订单支付全流程编排（双状态机 + 临界态保护）
 *
 * 核心设计：
 *   1. 双轨状态机：订单状态 WAIT_PAY→PAYING→PAY_CONFIRMING→PAID/CLOSED
 *      （超时迟到支付另走 REFUNDING→REFUNDED），支付记录状态独立推进；
 *      所有流转都是 transition CAS（旧状态 + version 乐观锁），抢不到即幂等返回
 *   2. 临界态保护：payDeadline 到期时若有支付在进行→进 PAY_CONFIRMING 保护期，
 *      等 protectUntil 最终判定，避免“用户已付钱但订单被关”的资损
 *   3. 迟到支付退款：订单已 CLOSED 但网关返回 SUCCESS→REFUNDING→REFUNDED
 *      自动退款，支付状态走 SUCCESS_LATE
 *   4. 支付成功：扣余额（保证金+尾款）→保证金转 OFFSET→支付记录 SUCCESS→写流水；
 *      违约关单：保证金 FORFEIT
 *   5. 调度队列维护都在事务提交后执行（afterCommit），失败仅记日志由 DB 扫描兜底
 */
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

    /**
     * 构造支付服务
     *
     * @param orderMapper              订单 Mapper（CAS 状态流转）
     * @param paymentRecordMapper      支付记录 Mapper
     * @param userMapper               用户 Mapper（余额结算）
     * @param fundFlowMapper           资金流水 Mapper
     * @param depositSettlementService 保证金结算服务
     * @param gateway                  模拟支付网关
     * @param scheduleQueue            支付调度延时队列
     * @param simulationControlEnabled 是否允许手动控制模拟结果（演示开关）
     */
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

    /**
     * 发起支付（幂等，事务内完成）
     *
     * 业务流程：
     *   1. 校验订单归属；非 WAIT_PAY 直接返回当前状态（幂等）
     *   2. 已过截止时间 → 先关单违约再返回
     *   3. CAS 将订单 WAIT_PAY→PAYING，失败说明状态已变，重读返回
     *   4. 创建 PROCESSING 支付记录并调用网关
     *   5. 网关 SUCCESS→完成支付；FAILED→回退 WAIT_PAY；PROCESSING→等待轮询
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID
     * @param request 支付请求（模拟模式）
     * @return 支付结果视图
     */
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

    /**
     * 轮询支付结果 — 推动支付状态的最终判定（前端轮询入口）
     *
     * 业务流程：
     *   1. 未支付/支付中且已过截止 → 先触发截止处理
     *   2. 已 PAID/退款类终态 → 直接返回
     *   3. 保护期已过 → 关单违约；若网关返回 SUCCESS 走迟到退款
     *   4. 查询网关最新结果：SUCCESS 完成支付；FAILED 回退/置失败
     *   5. 订单已 CLOSED 但支付迟到成功 → 自动退款
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID
     * @return 支付结果视图
     */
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

    /**
     * 支付截止处理（调度器与用户入口共用，CAS 幂等）
     *
     * 业务流程：
     *   1. 未到截止时间 → 不处理
     *   2. WAIT_PAY：有进行中的支付记录→进保护期；否则直接关单违约
     *   3. PAYING：有支付在进行→进保护期（等网关最终结果）
     *
     * @param orderId 订单ID
     * @param now     当前时间
     */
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

    /**
     * 保护期结束最终判定：网关 SUCCESS→完成支付；否则关单违约没收保证金
     *
     * @param orderId 订单ID
     * @param now     当前时间
     */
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

    /**
     * 手动设置模拟网关结果（需 simulation-control-enabled 开关，演示/测试用）
     * 设置前先把已过截止/保护期的订单推进到应有状态，再设置结果并轮询一次
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID
     * @param result  模拟结果（SUCCESS/PROCESSING/FAILED）
     * @return 支付结果视图
     */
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

    /**
     * 进入保护期：CAS 转 PAY_CONFIRMING 并投递保护期判定任务；
     * 进入后立即查一次网关，成功则直接完成支付，失败则置支付记录 FAILED
     * CAS 失败说明已被并发处理，加锁重读后返回
     *
     * @param order  订单实体
     * @param record 进行中的支付记录（可为 null）
     * @param now    当前时间
     */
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

    /**
     * 完成支付（核心账务方法，全部在同一事务）：
     *   1. CAS 转 PAID（仅 PAYING/PAY_CONFIRMING 可达）
     *   2. 扣用户余额（保证金+尾款一次扣，失败抛余额不足回滚）
     *   3. 保证金 FROZEN→OFFSET（抵扣货款）
     *   4. 支付记录置 SUCCESS + 写支付流水（唯一键幂等）
     *   5. 提交后清理调度队列
     *
     * @param order  订单实体
     * @param record 支付记录
     * @param now    当前时间
     * @return 支付结果视图
     */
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

    /**
     * 网关立即失败：CAS 回退 PAYING→WAIT_PAY（订单不关，可重试支付），支付记录置 FAILED
     *
     * @param order  订单实体
     * @param record 支付记录
     * @param now    当前时间
     * @return 支付结果视图
     */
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

    /**
     * 违约关单：CAS 转 CLOSED → 没收保证金（FORFEIT）→ 支付记录置 CLOSED
     * CAS 失败返回 false（已被并发处理，调用方重读状态）
     *
     * @param order          订单实体
     * @param expectedStatus 期望的当前状态（CAS 条件）
     * @param record         支付记录（可为 null）
     * @param now            当前时间
     * @return true=关单成功
     */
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

    /**
     * 迟到支付自动退款：订单已 CLOSED 但网关迟到返回 SUCCESS，
     * 走 CLOSED→REFUNDING→REFUNDED 两次 CAS，支付状态经 SUCCESS_LATE→REFUNDING→REFUNDED，
     * 支付与退款各写一条流水
     *
     * @param order  订单实体
     * @param record 支付记录
     * @param now    当前时间
     * @return 支付结果视图
     */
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

    /**
     * 构造支付/退款流水（bizNo={类型}:{payNo}，唯一键幂等）
     *
     * @param order 订单实体
     * @param payNo 支付单号
     * @param type  流水类型（PAYMENT/REFUND）
     * @return 流水实体
     */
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

    /**
     * 支付记录状态 CAS 流转（已是目标态直接返回），同步维护 paidAt/closedAt
     *
     * @param record 支付记录
     * @param target 目标状态
     * @param now    当前时间
     */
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

    /**
     * 取结果展示用支付记录：优先进行中记录，否则最新一条
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID
     * @return 支付记录或 null
     */
    private PaymentRecord resultRecord(Long orderId, Long buyerId) {
        PaymentRecord active = paymentRecordMapper.selectActiveByOrder(orderId);
        return active != null
                ? active
                : paymentRecordMapper.selectLatestByOrderAndUser(orderId, buyerId);
    }

    /**
     * CAS 失败后重读订单与支付记录（行锁）构造最新视图
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID
     * @return 支付结果视图
     */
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

    /**
     * 行锁重读订单并校验归属，不存在/非本人抛异常
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID
     * @return 最新订单实体
     */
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

    /**
     * 组装支付结果 VO（双状态 + 截止时间 + 保护期）
     *
     * @param order  订单实体
     * @param record 支付记录（可为 null）
     * @return 支付结果视图
     */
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

    /**
     * 解析请求中的模拟模式：缺省 SUCCESS；指定模式需开关开启
     *
     * @param request 支付请求
     * @return 期望的网关结果
     */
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

    /**
     * 解析模拟结果字符串（大小写不敏感，非法值抛参数错误）
     *
     * @param value 结果字符串
     * @return 网关结果枚举
     */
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

    /**
     * 加载订单并校验买家归属，非本人抛 403
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID
     * @return 订单实体
     */
    private Order requireOwnedOrder(Long orderId, Long buyerId) {
        Order order = requireOrder(orderId);
        if (buyerId == null || !buyerId.equals(order.getBuyerId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
        return order;
    }

    /**
     * 加载订单，不存在抛 404
     *
     * @param orderId 订单ID
     * @return 订单实体
     */
    private Order requireOrder(Long orderId) {
        Order order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        return order;
    }

    /** 订单状态码转枚举，非法状态抛 500 */
    private OrderStatus statusOf(Order order) {
        OrderStatus status = order.getStatus() == null
                ? null : OrderStatus.fromCode(order.getStatus());
        if (status == null) {
            throw new BizException(500, "Invalid order status");
        }
        return status;
    }

    /** 支付状态码转枚举，非法状态抛 500 */
    private PaymentStatus statusOf(PaymentRecord record) {
        PaymentStatus status = record.getStatus() == null
                ? null : PaymentStatus.fromCode(record.getStatus());
        if (status == null) {
            throw new BizException(500, "Invalid payment status");
        }
        return status;
    }

    /** 判断订单是否处于指定状态 */
    private boolean hasStatus(Order order, OrderStatus status) {
        return order.getStatus() != null
                && order.getStatus() == status.getCode();
    }

    /** 判断是否已过支付截止时间 */
    private boolean deadlineReached(Order order, LocalDateTime now) {
        return order.getPayDeadline() != null
                && !now.isBefore(order.getPayDeadline());
    }

    /** 判断是否已过保护期结束时间 */
    private boolean protectionReached(Order order, LocalDateTime now) {
        return order.getProtectUntil() != null
                && !now.isBefore(order.getProtectUntil());
    }

    /** 取订单乐观锁版本号，缺失抛 500 */
    private long requireVersion(Order order) {
        if (order.getVersion() == null) {
            throw new BizException(500, "Missing order version");
        }
        return order.getVersion();
    }

    /** 同步内存实体的状态与版本（避免 CAS 后重读 DB） */
    private void moveLocal(Order order, OrderStatus target, long version) {
        order.setStatus(target.getCode());
        order.setVersion(version);
    }

    /** 生成支付单号：PAY-{orderId}-{UUID} */
    private String newPayNo(Long orderId) {
        return "PAY-" + orderId + "-"
                + UUID.randomUUID().toString().replace("-", "");
    }

    /** 校验单行写入/CAS 成功，失败抛 409 */
    private void requireRow(int affected, String message) {
        if (affected != 1) {
            throw new BizException(409, message);
        }
    }

    /**
     * 事务提交后执行调度队列动作，无事务时立即执行
     *
     * @param action 待执行动作
     */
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

    /** 调度队列动作失败仅记日志（DB 扫描调度器兜底） */
    private void runScheduleAction(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException error) {
            log.error("Payment schedule synchronization failed", error);
        }
    }
}
