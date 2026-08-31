package com.dy.liveauction.service.payment.scheduler;

import com.dy.liveauction.common.enums.OrderStatus;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.service.payment.PaymentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 支付超时调度器 — 双路径驱动订单超时处理
 *
 * 主路径：从 Redis 延时队列领取到期任务（关单 + 保护期判定）
 * 兜底路径：定期扫 DB 中已过期但未处理的订单（防 Redis 丢任务/重启遗漏），
 *           同一订单两路径可能重复触发，由支付服务 CAS 幂等保护
 * 单订单处理异常不影响其他订单（fail-soft）
 */
@Slf4j
@Component
public class PaymentTimeoutScheduler {

    private final PaymentService paymentService;
    private final PaymentScheduleQueue scheduleQueue;
    private final OrderMapper orderMapper;
    private final int batchSize;

    /**
     * 构造调度器
     *
     * @param paymentService 支付服务（超时处理入口）
     * @param scheduleQueue  Redis 延时队列
     * @param orderMapper    订单 Mapper（DB 兜底扫描）
     * @param batchSize      单轮批量上限
     */
    public PaymentTimeoutScheduler(
            PaymentService paymentService,
            PaymentScheduleQueue scheduleQueue,
            OrderMapper orderMapper,
            @Value("${auction.payment.scheduler-batch-size:100}") int batchSize) {
        this.paymentService = paymentService;
        this.scheduleQueue = scheduleQueue;
        this.orderMapper = orderMapper;
        this.batchSize = batchSize;
    }

    /**
     * 主路径：领取到期的关单任务与保护期判定任务逐个处理
     * （批量额度在两类任务间共享，关单优先）
     */
    @Scheduled(fixedDelayString = "${auction.payment.scheduler-interval-ms:60000}")
    public void processRedisDuePayments() {
        LocalDateTime now = LocalDateTime.now();
        List<Long> deadlineIds = scheduleQueue.claimDueDeadlines(now, batchSize);
        for (Long orderId : deadlineIds) {
            processDeadline(orderId, now);
        }
        int remaining = Math.max(0, batchSize - deadlineIds.size());
        for (Long orderId :
                scheduleQueue.claimDueConfirmations(now, remaining)) {
            processProtection(orderId, now);
        }
    }

    /**
     * 兜底路径：扫 DB 中已过期但未处理的订单
     * PAY_CONFIRMING 走保护期判定，其余走截止关单
     */
    @Scheduled(fixedDelayString = "${auction.payment.recovery-interval-ms:60000}")
    public void recoverPaymentsFromDatabase() {
        LocalDateTime now = LocalDateTime.now();
        for (Order order :
                orderMapper.selectPaymentRecoveryCandidates(now, batchSize)) {
            try {
                if (order.getStatus() != null
                        && order.getStatus() == OrderStatus.PAY_CONFIRMING.getCode()) {
                    paymentService.handleProtectionEnd(order.getId(), now);
                } else {
                    paymentService.handleDeadline(order.getId(), now);
                }
            } catch (Exception error) {
                log.error("Payment recovery failed: orderId={}", order.getId(), error);
            }
        }
    }

    /**
     * 处理单个截止任务，成功后移除队列条目；失败记日志，由 DB 兜底重试
     *
     * @param orderId 订单ID
     * @param now     当前时间
     */
    private void processDeadline(Long orderId, LocalDateTime now) {
        try {
            paymentService.handleDeadline(orderId, now);
            scheduleQueue.removeDeadline(orderId);
        } catch (Exception error) {
            log.error("Payment deadline processing failed: orderId={}", orderId, error);
        }
    }

    /**
     * 处理单个保护期判定任务，失败记日志由 DB 兜底重试
     *
     * @param orderId 订单ID
     * @param now     当前时间
     */
    private void processProtection(Long orderId, LocalDateTime now) {
        try {
            paymentService.handleProtectionEnd(orderId, now);
            scheduleQueue.removeConfirmation(orderId);
        } catch (Exception error) {
            log.error("Payment protection processing failed: orderId={}", orderId, error);
        }
    }
}
