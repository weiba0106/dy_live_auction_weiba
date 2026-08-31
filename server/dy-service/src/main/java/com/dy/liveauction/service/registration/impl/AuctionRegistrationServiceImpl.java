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
 * 竞拍报名服务实现 — 保证金冻结 + 报名登记 + Redis 白名单同步
 *
 * 核心设计：
 *   1. 报名 = 冻结保证金：行锁拍品 → 幂等预检 → 仅 PENDING 可报名 →
 *      冻结余额 → 落报名记录 + 资金流水，全部在同一事务内
 *   2. 幂等：同用户重复报名直接返回已有记录（依赖唯一键 itemId+userId）
 *   3. Redis 白名单（可出价用户集合）在事务提交后同步（afterCommit），
 *      失败仅告警不回滚，崩溃恢复时会从 DB 重建白名单
 *   4. bizNo 规则：DEPOSIT_FREEZE:{itemId}:{userId}，配合唯一键防重复记账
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
     * 竞拍报名（冻结保证金，事务内完成）
     *
     * 业务流程：
     *   1. 行锁拍品（SELECT ... FOR UPDATE）并校验存在
     *   2. 幂等预检：已报名直接返回已有报名记录
     *   3. 校验拍品处于 PENDING 状态（报名期内）
     *   4. 按起拍价×保证金比例计算保证金，冻结用户余额（失败抛余额不足）
     *   5. 落报名记录（状态 FROZEN）+ 冻结流水
     *   6. 事务提交后同步 Redis 出价白名单
     *
     * 关键设计：
     *   - 行锁保证并发报名下拍品状态读取一致
     *   - 冻结余额与报名记录同事务，保证资金与报名一致
     *   - Redis 同步放在 afterCommit，避免事务回滚但白名单已写入
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @return 报名记录视图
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
     * 查询用户对某拍品的报名记录
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     * @return 报名视图，未报名返回 null
     */
    @Override
    public RegistrationVO get(Long itemId, Long userId) {
        AuctionRegistration registration = registrationMapper.selectByItemAndUser(itemId, userId);
        return registration == null ? null : RegistrationVO.from(registration);
    }

    /**
     * 查询用户的全部报名记录
     *
     * @param userId 用户ID
     * @return 报名视图列表
     */
    @Override
    public List<RegistrationVO> listByUser(Long userId) {
        return registrationMapper.selectByUser(userId).stream().map(RegistrationVO::from).collect(Collectors.toList());
    }

    /**
     * 查询某拍品所有保证金仍处于冻结状态的用户ID列表
     * （崩溃恢复时用于重建 Redis 出价白名单）
     *
     * @param itemId 拍品ID
     * @return 冻结中的用户ID列表
     */
    @Override
    public List<Long> listFrozenUserIds(Long itemId) {
        return registrationMapper.selectFrozenByItem(itemId).stream()
                .map(AuctionRegistration::getUserId).collect(Collectors.toList());
    }

    /**
     * 统计某拍品的报名人数
     *
     * @param itemId 拍品ID
     * @return 报名记录数
     */
    @Override
    public long count(Long itemId) {
        return registrationMapper.countByItem(itemId);
    }

    /**
     * 统计某拍品冻结的保证金总额
     *
     * @param itemId 拍品ID
     * @return 冻结保证金总额
     */
    @Override
    public BigDecimal sumFrozen(Long itemId) {
        return registrationMapper.sumFrozenByItem(itemId);
    }

    /**
     * 行锁拍品：SELECT ... FOR UPDATE，不存在则抛拍品不存在异常
     *
     * @param itemId 拍品ID
     * @return 加锁后的拍品实体
     */
    private AuctionItem lockItem(Long itemId) {
        AuctionItem item = itemMapper.selectByIdForUpdate(itemId);
        if (item == null) throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        return item;
    }

    /**
     * 校验拍品处于 PENDING（status=1）状态，否则报名已截止
     *
     * @param item 拍品实体
     */
    private void requirePending(AuctionItem item) {
        if (item.getStatus() == null || item.getStatus() != 1) {
            throw new BizException(400, "报名已截止");
        }
    }

    /**
     * 构造报名实体：编号 REG:{itemId}:{userId}，状态 FROZEN
     * 保证金比例缺失时回退默认比例
     *
     * @param item    拍品实体
     * @param userId  用户ID
     * @param deposit 已计算的保证金金额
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
     * 构造保证金冻结流水：bizNo=DEPOSIT_FREEZE:{itemId}:{userId}
     * 依赖 (biz_no, type) 唯一键防止重复记账
     *
     * @param registration 报名实体（须已插入以携带主键）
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
     * 注册事务提交后回调：确保 Redis 操作只在事务成功后执行
     * 无活动事务同步时跳过并告警
     *
     * @param action 提交后执行的动作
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
     * 同步出价白名单到 Redis（失败仅告警不抛出）
     * Redis 缺失不影响报名成功，崩溃恢复时由 DB 数据重建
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
