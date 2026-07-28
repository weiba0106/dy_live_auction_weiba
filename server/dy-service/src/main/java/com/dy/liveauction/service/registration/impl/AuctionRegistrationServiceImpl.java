package com.dy.liveauction.service.registration.impl;

import com.dy.liveauction.common.enums.FundFlowStatus;
import com.dy.liveauction.common.enums.FundFlowType;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.FundFlow;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.AuctionRegistrationMapper;
import com.dy.liveauction.dao.mapper.FundFlowMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.fund.DepositCalculator;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import com.dy.liveauction.service.registration.dto.RegistrationVO;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuctionRegistrationServiceImpl implements AuctionRegistrationService {
    private final AuctionItemMapper itemMapper;
    private final AuctionRegistrationMapper registrationMapper;
    private final FundFlowMapper fundFlowMapper;
    private final UserMapper userMapper;
    private final DepositCalculator calculator;
    private final RedisBidAdjudicator redisBidAdjudicator;

    @Override
    @Transactional
    public RegistrationVO register(Long itemId, Long userId) {
        AuctionItem item = lockItem(itemId);
        AuctionRegistration existing = registrationMapper.selectByItemAndUser(itemId, userId);
        if (existing != null) return RegistrationVO.from(existing);
        requirePending(item);

        BigDecimal deposit = calculator.calculate(item.getStartPrice(), item.getDepositRate());
        if (userMapper.freezeDeposit(userId, deposit) != 1) throw new BizException(ErrorCode.BALANCE_INSUFFICIENT);

        AuctionRegistration registration = newRegistration(item, userId, deposit);
        registrationMapper.insert(registration);
        fundFlowMapper.insert(freezeFlow(registration));
        runAfterCommit(() -> addRegistrantSafely(itemId, userId));
        return RegistrationVO.from(registration);
    }

    @Override
    public RegistrationVO get(Long itemId, Long userId) {
        AuctionRegistration registration = registrationMapper.selectByItemAndUser(itemId, userId);
        return registration == null ? null : RegistrationVO.from(registration);
    }

    @Override
    public List<RegistrationVO> listByUser(Long userId) {
        return registrationMapper.selectByUser(userId).stream().map(RegistrationVO::from).collect(Collectors.toList());
    }

    @Override
    public List<Long> listFrozenUserIds(Long itemId) {
        return registrationMapper.selectFrozenByItem(itemId).stream()
                .map(AuctionRegistration::getUserId).collect(Collectors.toList());
    }

    @Override
    public long count(Long itemId) {
        return registrationMapper.countByItem(itemId);
    }

    @Override
    public BigDecimal sumFrozen(Long itemId) {
        return registrationMapper.sumFrozenByItem(itemId);
    }

    private AuctionItem lockItem(Long itemId) {
        AuctionItem item = itemMapper.selectByIdForUpdate(itemId);
        if (item == null) throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        return item;
    }

    private void requirePending(AuctionItem item) {
        if (item.getStatus() == null || item.getStatus() != 1) {
            throw new BizException(400, "报名已截止");
        }
    }

    private AuctionRegistration newRegistration(AuctionItem item, Long userId, BigDecimal deposit) {
        AuctionRegistration registration = new AuctionRegistration();
        registration.setRegistrationNo("REG:" + item.getId() + ":" + userId);
        registration.setItemId(item.getId());
        registration.setUserId(userId);
        registration.setDepositRate(item.getDepositRate() == null ? DepositCalculator.DEFAULT_RATE : item.getDepositRate());
        registration.setDepositAmount(deposit);
        registration.setStatus(RegistrationStatus.FROZEN.getCode());
        registration.setRegisteredAt(LocalDateTime.now());
        return registration;
    }

    private FundFlow freezeFlow(AuctionRegistration registration) {
        FundFlow flow = new FundFlow();
        flow.setFlowNo(UUID.randomUUID().toString().replace("-", ""));
        flow.setBizNo("DEPOSIT_FREEZE:" + registration.getItemId() + ":" + registration.getUserId());
        flow.setRegistrationId(registration.getId());
        flow.setItemId(registration.getItemId());
        flow.setUserId(registration.getUserId());
        flow.setAmount(registration.getDepositAmount());
        flow.setType(FundFlowType.DEPOSIT_FREEZE.getCode());
        flow.setStatus(FundFlowStatus.SUCCESS.getCode());
        return flow;
    }

    private void runAfterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            log.warn("报名后的 Redis 同步被跳过：当前没有活动事务同步");
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private void addRegistrantSafely(Long itemId, Long userId) {
        try {
            redisBidAdjudicator.addRegistrant(itemId, userId);
        } catch (Exception e) {
            log.warn("报名后同步 Redis 失败: itemId={}, userId={}", itemId, userId, e);
        }
    }
}
