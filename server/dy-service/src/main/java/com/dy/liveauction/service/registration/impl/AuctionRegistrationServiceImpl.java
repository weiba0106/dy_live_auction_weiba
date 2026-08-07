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

/**
 * 拍卖报名服务实现
 *
 * 核心功能：
 *   - 用户报名参加拍卖
 *   - 冻结用户保证金
 *   - 同步报名信息到Redis
 *
 * 业务流程：
 *   1. 锁定拍品，防止并发报名
 *   2. 检查是否已报名（幂等）
 *   3. 检查拍卖是否仍可报名（PENDING状态）
 *   4. 计算保证金并冻结
 *   5. 创建报名记录
 *   6. 记录资金流水
 *   7. 事务提交后同步到Redis
 */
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

    /**
     * 用户报名参加拍卖
     *
     * 业务流程：
     *   1. 锁定拍品记录（selectByIdForUpdate）
     *   2. 检查是否已报名（幂等，直接返回）
     *   3. 校验拍卖处于可报名状态（PENDING）
     *   4. 计算保证金金额
     *   5. 冻结用户资金
     *   6. 创建报名记录（状态为FROZEN）
     *   7. 记录资金流水
     *   8. 事务提交后同步到Redis报名列表
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @return 报名信息VO
     */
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

    /**
     * 获取用户的报名信息
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @return 报名信息（未报名返回null）
     */
    @Override
    public RegistrationVO get(Long itemId, Long userId) {
        AuctionRegistration registration = registrationMapper.selectByItemAndUser(itemId, userId);
        return registration == null ? null : RegistrationVO.from(registration);
    }

    /**
     * 查询用户的所有报名记录
     *
     * @param userId 用户ID
     * @return 报名列表
     */
    @Override
    public List<RegistrationVO> listByUser(Long userId) {
        return registrationMapper.selectByUser(userId).stream().map(RegistrationVO::from).collect(Collectors.toList());
    }

    /**
     * 获取拍卖所有冻结状态的用户ID列表
     *
     * 用于Redis初始化时加载报名用户
     *
     * @param itemId 拍品ID
     * @return 冻结状态的用户ID列表
     */
    @Override
    public List<Long> listFrozenUserIds(Long itemId) {
        return registrationMapper.selectFrozenByItem(itemId).stream()
                .map(AuctionRegistration::getUserId).collect(Collectors.toList());
    }

    /**
     * 统计拍卖的报名人数
     *
     * @param itemId 拍品ID
     * @return 报名数量
     */
    @Override
    public long count(Long itemId) {
        return registrationMapper.countByItem(itemId);
    }

    /**
     * 统计拍卖冻结的保证金总额
     *
     * @param itemId 拍品ID
     * @return 冻结保证金总额
     */
    @Override
    public BigDecimal sumFrozen(Long itemId) {
        return registrationMapper.sumFrozenByItem(itemId);
    }

    /**
     * 锁定拍品记录
     *
     * @param itemId 拍品ID
     * @return 拍品实体
     * @throws BizException 拍品不存在
     */
    private AuctionItem lockItem(Long itemId) {
        AuctionItem item = itemMapper.selectByIdForUpdate(itemId);
        if (item == null) throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        return item;
    }

    /**
     * 校验拍卖是否可以报名
     *
     * 只有PENDING状态的拍卖可以报名
     *
     * @param item 拍品
     * @throws BizException 已开始或已结束
     */
    private void requirePending(AuctionItem item) {
        if (item.getStatus() == null || item.getStatus() != 1) {
            throw new BizException(400, "报名已截止");
        }
    }

    /**
     * 创建新的报名记录
     *
     * @param item   拍品
     * @param userId 用户ID
     * @param deposit 保证金金额
     * @return 报名实体
     */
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

    /**
     * 创建保证金冻结的资金流水
     *
     * @param registration 报名记录
     * @return 资金流水实体
     */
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

    /**
     * 事务提交后执行操作
     *
     * 报名同步到Redis必须在事务成功后执行
     * 避免事务回滚但Redis已更新的不一致问题
     *
     * @param action 要执行的动作
     */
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

    /**
     * 安全同步报名到Redis
     *
     * 尽力而为模式，失败只记录警告日志
     * 不影响主流程
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     */
    private void addRegistrantSafely(Long itemId, Long userId) {
        try {
            redisBidAdjudicator.addRegistrant(itemId, userId);
        } catch (Exception e) {
            log.warn("报名后同步 Redis 失败: itemId={}, userId={}", itemId, userId, e);
        }
    }
}
