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

@Service
@Slf4j
public class OrderServiceImpl implements OrderService {

    private final OrderMapper orderMapper;
    private final PaymentScheduleQueue paymentScheduleQueue;

    public OrderServiceImpl(
            OrderMapper orderMapper,
            PaymentScheduleQueue paymentScheduleQueue) {
        this.orderMapper = orderMapper;
        this.paymentScheduleQueue = paymentScheduleQueue;
    }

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

    @Override
    public List<Order> listByBuyer(Long buyerId) {
        return orderMapper.selectList(
                new LambdaQueryWrapper<Order>()
                        .eq(Order::getBuyerId, buyerId)
                        .orderByDesc(Order::getId));
    }

    @Override
    public Order findByItemId(Long itemId) {
        return orderMapper.selectByItemId(itemId);
    }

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
