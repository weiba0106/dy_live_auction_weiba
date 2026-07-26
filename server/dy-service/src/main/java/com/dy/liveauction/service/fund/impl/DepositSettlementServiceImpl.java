package com.dy.liveauction.service.fund.impl;

import com.dy.liveauction.common.enums.FundFlowStatus;
import com.dy.liveauction.common.enums.FundFlowType;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.FundFlow;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.AuctionRegistrationMapper;
import com.dy.liveauction.dao.mapper.FundFlowMapper;
import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.fund.DepositSettlementService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

@Service
@RequiredArgsConstructor
public class DepositSettlementServiceImpl implements DepositSettlementService {

    private final AuctionRegistrationMapper registrationMapper;
    private final UserMapper userMapper;
    private final FundFlowMapper fundFlowMapper;
    private final OrderMapper orderMapper;

    @Override
    @Transactional
    public void release(Long itemId, Long userId, String reason) {
        AuctionRegistration registration =
                registrationMapper.selectByItemAndUser(itemId, userId);
        if (registration == null) {
            return;
        }
        releaseRegistration(registration, reason);
    }

    @Override
    @Transactional
    public void releaseAll(Long itemId, String reason) {
        List<AuctionRegistration> frozen = registrationMapper.selectFrozenByItem(itemId);
        for (AuctionRegistration registration : frozen) {
            releaseRegistration(registration, reason);
        }
    }

    @Override
    @Transactional
    public void releaseLosers(Long itemId, Long winnerId, String reason) {
        List<AuctionRegistration> frozen = registrationMapper.selectFrozenByItem(itemId);
        for (AuctionRegistration registration : frozen) {
            if (!Objects.equals(winnerId, registration.getUserId())) {
                releaseRegistration(registration, reason);
            }
        }
    }

    @Override
    @Transactional
    public void offsetWinner(Long orderId) {
        transitionWinner(orderId, RegistrationStatus.OFFSET,
                FundFlowType.DEPOSIT_OFFSET, "DEPOSIT_OFFSET:" + orderId, false);
    }

    @Override
    @Transactional
    public void forfeitWinner(Long orderId) {
        transitionWinner(orderId, RegistrationStatus.FORFEITED,
                FundFlowType.DEPOSIT_FORFEIT, "DEPOSIT_FORFEIT:" + orderId, true);
    }

    private void releaseRegistration(AuctionRegistration registration, String reason) {
        validateRegistration(registration);
        LocalDateTime now = LocalDateTime.now();
        int transitioned = registrationMapper.transitionStatus(
                registration.getId(),
                RegistrationStatus.FROZEN.getCode(),
                RegistrationStatus.RELEASED.getCode(),
                now);
        if (transitioned == 0) {
            return;
        }
        if (userMapper.releaseDeposit(
                registration.getUserId(), registration.getDepositAmount()) != 1) {
            throw new BizException(500, "Failed to release auction deposit");
        }
        String bizNo = "DEPOSIT_RELEASE:" + registration.getItemId()
                + ":" + registration.getUserId();
        requireLedgerInsert(fundFlowMapper.insert(flow(
                registration, null, bizNo, FundFlowType.DEPOSIT_RELEASE)));
    }

    private void transitionWinner(
            Long orderId,
            RegistrationStatus targetStatus,
            FundFlowType flowType,
            String bizNo,
            boolean removeFrozenBalance) {
        Order order = orderMapper.selectById(orderId);
        if (order == null) {
            throw new BizException(ErrorCode.ORDER_NOT_FOUND);
        }
        AuctionRegistration registration = registrationMapper.selectByItemAndUser(
                order.getItemId(), order.getBuyerId());
        if (registration == null) {
            throw new BizException(409, "Winner registration not found");
        }
        validateRegistration(registration);
        int transitioned = registrationMapper.transitionStatus(
                registration.getId(),
                RegistrationStatus.FROZEN.getCode(),
                targetStatus.getCode(),
                LocalDateTime.now());
        if (transitioned == 0) {
            return;
        }
        if (removeFrozenBalance
                && userMapper.forfeitDeposit(
                registration.getUserId(), registration.getDepositAmount()) != 1) {
            throw new BizException(500, "Failed to forfeit auction deposit");
        }
        requireLedgerInsert(fundFlowMapper.insert(
                flow(registration, orderId, bizNo, flowType)));
    }

    private void requireLedgerInsert(int inserted) {
        if (inserted != 1) {
            throw new BizException(500, "Failed to write auction fund ledger");
        }
    }

    private void validateRegistration(AuctionRegistration registration) {
        BigDecimal amount = registration.getDepositAmount();
        if (registration.getId() == null
                || registration.getItemId() == null
                || registration.getUserId() == null
                || amount == null
                || amount.signum() < 0) {
            throw new BizException(500, "Invalid frozen registration amount");
        }
    }

    private FundFlow flow(
            AuctionRegistration registration,
            Long orderId,
            String bizNo,
            FundFlowType type) {
        FundFlow flow = new FundFlow();
        flow.setFlowNo(bizNo);
        flow.setBizNo(bizNo);
        flow.setRegistrationId(registration.getId());
        flow.setOrderId(orderId);
        flow.setItemId(registration.getItemId());
        flow.setUserId(registration.getUserId());
        flow.setAmount(registration.getDepositAmount());
        flow.setType(type.getCode());
        flow.setStatus(FundFlowStatus.SUCCESS.getCode());
        return flow;
    }
}
