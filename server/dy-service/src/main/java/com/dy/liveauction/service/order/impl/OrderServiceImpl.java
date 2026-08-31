package com.dy.liveauction.service.order.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dy.liveauction.common.enums.OrderStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.service.order.OrderService;
import com.dy.liveauction.service.payment.scheduler.PaymentScheduleQueue;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 订单服务实现 — 结算订单创建（含支付保护期设计）
 *
 * 关键设计：
 *   1. 幂等：同一拍品只能有一单（先查后建 + 唯一键冲突兜底），
 *      重复触发返回已有单并补投截止任务
 *   2. 应付金额 = 成交价 - 保证金抵扣（保证金在支付成功时转 OFFSET）
 *   3. 双时间窗口：payDeadline=结算后 15 分钟（支付截止）；
 *      protectUntil=18 分钟（保护期：截止后 3 分钟内支付回调仍可抢单成功，
 *      解决超时关单与支付回调的竞态）
 *   4. 截止任务在事务提交后投递（runAfterCommit），投递失败不影响订单，
 *      由 DB 扫描兜底调度器补偿
 */
@Service
@Slf4j
public class OrderServiceImpl implements OrderService {

    private final OrderMapper orderMapper;
    private final PaymentScheduleQueue paymentScheduleQueue;

    /**
     * 构造订单服务
     *
     * @param orderMapper          订单 Mapper
     * @param paymentScheduleQueue 支付截止延时队列
     */
    public OrderServiceImpl(
            OrderMapper orderMapper,
            PaymentScheduleQueue paymentScheduleQueue) {
        this.orderMapper = orderMapper;
        this.paymentScheduleQueue = paymentScheduleQueue;
    }

    /**
     * 创建结算订单（幂等，事务内完成）
     *
     * 业务流程：
     *   1. 已有订单→补投截止任务后返回（幂等）
     *   2. 校验拍品已成交且中标人与报名一致
     *   3. 计算应付金额 = 成交价 - 保证金（负数拒绝）
     *   4. 建单：WAIT_PAY + payDeadline(15分钟) + protectUntil(18分钟)
     *   5. 唯一键冲突时重查已有单返回（并发幂等兜底）
     *
     * @param item               拍品实体
     * @param winnerRegistration 中标人报名记录
     * @param settledAt          结算时刻
     * @return 订单实体
     */
    @Override
    @Transactional
    public Order createSettlementOrder(
            AuctionItem item,
            AuctionRegistration winnerRegistration,
            LocalDateTime settledAt) {
        Order existing = findByItemId(item.getId());
        if (existing != null) {
            scheduleDeadline(existing);
            return existing;
        }
        if (item.getStatus() == null || item.getStatus() != 4
                || item.getWinnerId() == null
                || !item.getWinnerId().equals(winnerRegistration.getUserId())) {
            throw new BizException(409, "Auction winner does not match settlement");
        }
        BigDecimal finalPrice = item.getCurrentPrice()
                .setScale(2, RoundingMode.UNNECESSARY);
        BigDecimal deposit = winnerRegistration.getDepositAmount()
                .setScale(2, RoundingMode.UNNECESSARY);
        BigDecimal payable = finalPrice.subtract(deposit)
                .setScale(2, RoundingMode.UNNECESSARY);
        if (payable.signum() < 0) {
            throw new BizException(500, "Auction payable amount cannot be negative");
        }

        Order order = new Order();
        order.setItemId(item.getId());
        order.setBuyerId(winnerRegistration.getUserId());
        order.setSellerId(item.getMerchantId());
        order.setFinalPrice(finalPrice);
        order.setDepositAmount(deposit);
        order.setPayableAmount(payable);
        order.setStatus(OrderStatus.WAIT_PAY.getCode());
        order.setPayDeadline(settledAt.plusMinutes(15));
        order.setProtectUntil(settledAt.plusMinutes(18));
        order.setVersion(0L);
        try {
            if (orderMapper.insert(order) != 1) {
                throw new BizException(500, "Failed to create settlement order");
            }
            scheduleDeadline(order);
            return order;
        } catch (DuplicateKeyException duplicate) {
            Order concurrent = findByItemId(item.getId());
            if (concurrent != null) {
                scheduleDeadline(concurrent);
                return concurrent;
            }
            throw duplicate;
        }
    }

    /**
     * 查询买家订单列表（按 ID 倒序）
     *
     * @param buyerId 买家用户ID
     * @return 订单列表
     */
    @Override
    public List<Order> listByBuyer(Long buyerId) {
        return orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getBuyerId, buyerId)
                        .orderByDesc(Order::getId));
    }

    /**
     * 按拍品ID查订单
     *
     * @param itemId 拍品ID
     * @return 订单或 null
     */
    @Override
    public Order findByItemId(Long itemId) {
        return orderMapper.selectByItemId(itemId);
    }

    /**
     * 投递支付截止关单任务（仅 WAIT_PAY 订单）
     * 事务活跃时注册 afterCommit 执行，避免事务回滚后残留延时任务；
     * 投递失败仅记日志，由 DB 扫描兜底调度器补偿
     *
     * @param order 订单实体
     */
    private void scheduleDeadline(Order order) {
        if (order.getId() == null
                || order.getPayDeadline() == null
                || order.getStatus() == null
                || order.getStatus() != OrderStatus.WAIT_PAY.getCode()) {
            return;
        }
        Runnable schedule = () -> {
            try {
                paymentScheduleQueue.scheduleDeadline(
                        order.getId(), order.getPayDeadline());
            } catch (RuntimeException error) {
                log.error("Payment deadline scheduling failed; DB recovery remains active: orderId={}",
                        order.getId(), error);
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            schedule.run();
                        }
                    });
        } else {
            schedule.run();
        }
    }
}
