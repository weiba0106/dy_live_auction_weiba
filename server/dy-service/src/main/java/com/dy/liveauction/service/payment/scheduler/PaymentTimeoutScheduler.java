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

@Slf4j
@Component
public class PaymentTimeoutScheduler {

    private final PaymentService paymentService;
    private final PaymentScheduleQueue scheduleQueue;
    private final OrderMapper orderMapper;
    private final int batchSize;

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

    private void processDeadline(Long orderId, LocalDateTime now) {
        try {
            paymentService.handleDeadline(orderId, now);
            scheduleQueue.removeDeadline(orderId);
        } catch (Exception error) {
            log.error("Payment deadline processing failed: orderId={}", orderId, error);
        }
    }

    private void processProtection(Long orderId, LocalDateTime now) {
        try {
            paymentService.handleProtectionEnd(orderId, now);
            scheduleQueue.removeConfirmation(orderId);
        } catch (Exception error) {
            log.error("Payment protection processing failed: orderId={}", orderId, error);
        }
    }
}
