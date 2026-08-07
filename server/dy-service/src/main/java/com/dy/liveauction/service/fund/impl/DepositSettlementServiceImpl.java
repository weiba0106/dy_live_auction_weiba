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
 * 保证金结算服务实现
 *
 * 核心功能：
 *   - 释放/没收保证金
 *   - 维护报名状态流转
 *   - 记录资金流水
 *
 * 设计要点：
 *   - 使用乐观锁（transitionStatus）保证状态转换原子性
 *   - 资金操作与状态转换在同一个事务中
 *   - 资金流水记录完整审计轨迹
 */
@Service
@RequiredArgsConstructor
public class DepositSettlementServiceImpl implements DepositSettlementService {

    private final AuctionRegistrationMapper registrationMapper;
    private final UserMapper userMapper;
    private final FundFlowMapper fundFlowMapper;
    private final OrderMapper orderMapper;

    /**
     * 释放单个用户的保证金
     *
     * 幂等设计：如果用户未报名，直接返回
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @param reason 释放原因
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
     * 释放拍品所有报名者的保证金
     *
     * 遍历所有FROZEN状态的报名记录，逐个释放
     *
     * @param itemId 拍品ID
     * @param reason 释放原因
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
     * 释放失败者的保证金（保留胜者）
     *
     * 与releaseAll类似，但跳过胜者
     *
     * @param itemId    拍品ID
     * @param winnerId  胜者ID
     * @param reason    释放原因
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
     * 抵扣胜者保证金
     *
     * 状态流转：FROZEN → OFFSET
     * 资金变动：冻结余额 → 订单抵扣（不退还）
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
     * 没收胜者保证金
     *
     * 状态流转：FROZEN → FORFEITED
     * 资金变动：冻结余额被扣除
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
     * 释放单个报名记录
     *
     * 处理流程：
     *   1. 校验报名记录有效性
     *   2. 乐观锁更新状态（FROZEN → RELEASED）
     *   3. 解冻用户资金
     *   4. 记录资金流水
     *
     * @param registration 报名记录
     * @param reason       释放原因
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
     * 处理胜者保证金的转换（抵扣/没收）
     *
     * 处理流程：
     *   1. 根据orderId查询订单
     *   2. 查询胜者报名记录
     *   3. 校验状态有效性
     *   4. 乐观锁更新状态
     *   5. 根据removeFrozenBalance决定是否没收资金
     *   6. 记录资金流水
     *
     * @param orderId            订单ID
     * @param targetStatus       目标状态（OFFSET/FORFEITED）
     * @param flowType           资金流类型
     * @param bizNo              业务编号
     * @param removeFrozenBalance 是否扣除冻结余额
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
     * 确保资金流水记录插入成功
     *
     * @param inserted 插入行数
     * @throws BizException 插入失败
     */
    private void requireLedgerInsert(int inserted) {
        if (inserted != 1) {
            throw new BizException(500, "Failed to write auction fund ledger");
        }
    }

    /**
     * 校验报名记录的有效性
     *
     * @param registration 报名记录
     * @throws BizException 数据无效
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
     * 构建资金流水记录
     *
     * @param registration 报名记录
     * @param orderId      订单ID（可为null）
     * @param bizNo        业务编号
     * @param type         资金流类型
     * @return 资金流水实体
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
