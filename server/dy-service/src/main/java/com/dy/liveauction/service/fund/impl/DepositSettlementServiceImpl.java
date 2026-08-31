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

/**
 * 保证金结算服务实现 — 保证金状态机流转 + 资金流水记账
 *
 * 关键设计：
 *   1. 报名状态 CAS 流转（transitionStatus WHERE status=FROZEN），影响行数=0
 *      表示已被处理，幂等返回，天然防并发重复解冻
 *   2. 流水唯一键 uk_fund_flows_biz_type(biz_no, type) 保证记账不重，
 *      bizNo 规则：DEPOSIT_RELEASE:{itemId}:{userId} / DEPOSIT_OFFSET:{orderId} /
 *      DEPOSIT_FORFEIT:{orderId}
 *   3. 解冻/没收都同步调整用户余额（releaseDeposit/forfeitDeposit），
 *      失败抛异常回滚整个事务，保证账务一致
 *   4. 抵扣（OFFSET）不动余额：保证金转作货款，只转状态 + 记账
 */
@Service
@RequiredArgsConstructor
public class DepositSettlementServiceImpl implements DepositSettlementService {

    private final AuctionRegistrationMapper registrationMapper;
    private final UserMapper userMapper;
    private final FundFlowMapper fundFlowMapper;
    private final OrderMapper orderMapper;

    /**
     * 解冻单个用户保证金，报名不存在直接返回（幂等）
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @param reason 解冻原因
     */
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

    /**
     * 解冻拍品下全部冻结中的保证金（取消/流拍场景）
     *
     * @param itemId 拍品ID
     * @param reason 解冻原因
     */
    @Override
    @Transactional
    public void releaseAll(Long itemId, String reason) {
        List<AuctionRegistration> frozen = registrationMapper.selectFrozenByItem(itemId);
        for (AuctionRegistration registration : frozen) {
            releaseRegistration(registration, reason);
        }
    }

    /**
     * 解冻除中标人外的全部保证金（中标人保证金留作货款抵扣）
     *
     * @param itemId   拍品ID
     * @param winnerId 中标人用户ID
     * @param reason   解冻原因
     */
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

    /**
     * 中标人保证金抵扣货款：FROZEN → OFFSET，不动用户余额
     *
     * @param orderId 订单ID
     */
    @Override
    @Transactional
    public void offsetWinner(Long orderId) {
        transitionWinner(orderId, RegistrationStatus.OFFSET,
                FundFlowType.DEPOSIT_OFFSET, "DEPOSIT_OFFSET:" + orderId, false);
    }

    /**
     * 中标人保证金没收：FROZEN → FORFEITED，同时扣减冻结余额
     *
     * @param orderId 订单ID
     */
    @Override
    @Transactional
    public void forfeitWinner(Long orderId) {
        transitionWinner(orderId, RegistrationStatus.FORFEITED,
                FundFlowType.DEPOSIT_FORFEIT, "DEPOSIT_FORFEIT:" + orderId, true);
    }

    /**
     * 解冻单条报名：CAS 转 RELEASED → 返还用户余额 → 写解冻流水
     * CAS 影响行数=0 表示已被处理，幂等返回
     *
     * @param registration 报名记录
     * @param reason       解冻原因
     */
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

    /**
     * 中标人保证金状态流转通用逻辑（抵扣/没收共用）：
     * 定位订单对应报名 → CAS 转目标态 → 可选扣减余额 → 写流水
     *
     * @param orderId             订单ID
     * @param targetStatus        目标状态（OFFSET/FORFEITED）
     * @param flowType            流水类型
     * @param bizNo               流水业务号
     * @param removeFrozenBalance 是否同步扣减冻结余额（没收=true，抵扣=false）
     */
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

    /**
     * 校验流水插入成功，失败抛异常回滚事务（账务不允许部分成功）
     *
     * @param inserted 插入影响行数
     */
    private void requireLedgerInsert(int inserted) {
        if (inserted != 1) {
            throw new BizException(500, "Failed to write auction fund ledger");
        }
    }

    /**
     * 校验报名记录完整性（ID/金额非空且非负）
     *
     * @param registration 报名记录
     */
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

    /**
     * 构造资金流水实体（状态直接置 SUCCESS，与报名状态流转同事务）
     *
     * @param registration 报名记录
     * @param orderId      订单ID（解冻场景为 null）
     * @param bizNo        业务号（同时作为幂等唯一键的一部分）
     * @param type         流水类型
     * @return 流水实体
     */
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
