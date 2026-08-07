package com.dy.liveauction.service.auction.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.IPage;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.LiveRoom;
import com.dy.liveauction.dao.entity.User;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.dao.mapper.LiveRoomMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auction.AuctionService;
import com.dy.liveauction.service.auction.AuctionRuleValidator;
import com.dy.liveauction.service.auction.dto.AuctionCreateRequest;
import com.dy.liveauction.service.auction.dto.AuctionDetailVO;
import com.dy.liveauction.service.auction.dto.BidResultVO;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicationResult;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService.PendingCancellationResult;
import com.dy.liveauction.service.auction.state.AuctionStateMachine;
import com.dy.liveauction.service.auction.ws.AuctionWsBroadcaster;
import com.dy.liveauction.service.auction.ws.dto.AuctionEventMessage;
import com.dy.liveauction.service.auction.ws.dto.BidUpdateMessage;
import com.dy.liveauction.service.auction.ws.dto.OutbidMessage;
import com.dy.liveauction.service.cache.CacheService;
import com.dy.liveauction.service.event.AuctionStatusChangeEvent;
import com.dy.liveauction.service.fund.DepositCalculator;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AuctionServiceImpl implements AuctionService {

    private final AuctionItemMapper auctionItemMapper;
    private final LiveRoomMapper liveRoomMapper;
    private final UserMapper userMapper;
    private final BidMapper bidMapper;
    private final AuctionWsBroadcaster broadcaster;
    private final CacheService cacheService;
    private final RedisBidAdjudicator redisBidAdjudicator;
    private final AuctionStateMachine stateMachine = new AuctionStateMachine();
    private final ApplicationEventPublisher eventPublisher;
    private final AuctionRuleValidator auctionRuleValidator;
    private final AuctionRegistrationService registrationService;
    private final AuctionCancellationPersistenceService cancellationPersistenceService;
    private final AuctionSettlementService settlementService;

    /**
     * 发布竞拍商品
     *
     * 业务流程：
     *   1. 校验竞拍规则（起拍价、加价幅度、封顶价）
     *   2. 校验直播间存在且属于当前商家
     *   3. 校验直播间正在开播中（status=2）
     *   4. 创建拍品记录（状态为PENDING待开始）
     *   5. 事务提交后初始化Redis状态
     *
     * 关键设计：
     *   - 使用runAfterCommit确保Redis初始化在事务成功后执行
     *   - 避免事务回滚但Redis已初始化的不一致问题
     *
     * @param merchantId 商家ID
     * @param req        创建请求
     * @return 创建的拍品实体
     */
    @Override
    @Transactional
    public AuctionItem createAuction(Long merchantId, AuctionCreateRequest req) {
        auctionRuleValidator.validate(req.getStartPrice(), req.getIncrementAmount(), req.getMaxPrice());
        LiveRoom room = liveRoomMapper.selectById(req.getRoomId());
        if (room == null) throw new BizException(404, "直播间不存在");
        if (!room.getMerchantId().equals(merchantId)) throw new BizException(403, "无权在此直播间发布竞拍");
        if (room.getStatus() != 2) throw new BizException(400, "直播间未开播，无法发布竞拍");

        AuctionItem item = new AuctionItem();
        item.setRoomId(req.getRoomId());
        item.setMerchantId(merchantId);
        item.setName(req.getName());
        item.setDescription(req.getDescription());
        item.setImages(toJsonArray(req.getImages()));
        item.setStartPrice(req.getStartPrice() != null ? req.getStartPrice() : BigDecimal.ZERO);
        item.setDepositRate(DepositCalculator.DEFAULT_RATE);
        item.setIncrementAmount(req.getIncrementAmount());
        item.setMaxPrice(req.getMaxPrice());
        item.setDurationMinutes(req.getDurationMinutes());
        item.setDelaySeconds(req.getDelaySeconds() != null ? req.getDelaySeconds() : 10);
        item.setCurrentPrice(item.getStartPrice());
        item.setStatus(1);
        auctionItemMapper.insert(item);
        runAfterCommit(() -> {
            AuctionItem latest = auctionItemMapper.selectById(item.getId());
            if (latest == null
                    || latest.getStatus() == null
                    || latest.getStatus() != AuctionStatus.PENDING.getCode()) {
                log.info("Skip pending Redis initialization after status change: itemId={}",
                        item.getId());
                return;
            }
            invalidateAuctionCaches(latest);
            if (!redisBidAdjudicator.initializeAuction(latest, List.of())) {
                log.info("Redis preserved terminal state during pending initialization: itemId={}",
                        item.getId());
            }
        });
        return item;
    }

    /**
     * 修改未开始的竞拍规则
     *
     * 限制条件：
     *   - 只能修改PENDING状态的拍卖
     *   - 若已有用户报名，则不可修改起拍价和竞拍规则
     *   - 但可以修改商品描述、图片等信息
     *
     * @param itemId     拍品ID
     * @param merchantId 商家ID（权限校验）
     * @param req        修改请求
     */
    @Override
    @Transactional
    public void updateAuction(Long itemId, Long merchantId, AuctionCreateRequest req) {
        AuctionItem item = requirePendingForUpdate(itemId, merchantId);
        BigDecimal startPrice = req.getStartPrice() != null ? req.getStartPrice() : item.getStartPrice();
        BigDecimal incrementAmount = req.getIncrementAmount() != null ? req.getIncrementAmount() : item.getIncrementAmount();
        BigDecimal maxPrice = req.getMaxPrice() != null ? req.getMaxPrice() : item.getMaxPrice();
        Integer durationMinutes = req.getDurationMinutes() != null ? req.getDurationMinutes() : item.getDurationMinutes();
        Integer delaySeconds = req.getDelaySeconds() != null ? req.getDelaySeconds() : item.getDelaySeconds();
        auctionRuleValidator.validate(startPrice, incrementAmount, maxPrice);
        if (registrationService.count(itemId) > 0 && rulesChanged(item, startPrice, incrementAmount,
                maxPrice, durationMinutes, delaySeconds)) {
            throw new BizException(409, "已有用户报名，起拍价和竞拍规则不可修改");
        }
        item.setName(req.getName());
        item.setDescription(req.getDescription());
        item.setImages(toJsonArray(req.getImages()));
        item.setStartPrice(startPrice);
        item.setIncrementAmount(incrementAmount);
        item.setMaxPrice(maxPrice);
        item.setDurationMinutes(durationMinutes);
        item.setDelaySeconds(delaySeconds);
        auctionItemMapper.updateById(item);
        runAfterCommit(() -> invalidateAuctionCaches(item));
    }

    /**
     * 查看竞拍详情（面向用户）
     *
     * 使用缓存加速，缓存2秒
     * 如果拍卖正在进行中，会叠加Redis实时状态
     *
     * @param itemId 拍品ID
     * @return 拍卖详情VO
     */
    @Override
    public AuctionDetailVO getDetail(Long itemId) {
        AuctionDetailVO detail = cacheService.getOrLoad("cache:item:" + itemId,
                AuctionDetailVO.class, Duration.ofSeconds(2),
                () -> toDetail(mustGet(itemId)));
        return overlayLiveState(detail);
    }

    /**
     * 查看竞拍详情（面向用户，带个人报名信息）
     *
     * 如果当前用户已报名，会额外返回报名状态和保证金信息
     *
     * @param itemId 拍品ID
     * @param userId 用户ID（可为null）
     * @return 拍卖详情VO（包含个人报名信息）
     */
    @Override
    public AuctionDetailVO getDetail(Long itemId, Long userId) {
        AuctionDetailVO detail = overlayLiveState(toDetail(mustGet(itemId)));
        if (userId == null) return detail;

        com.dy.liveauction.service.registration.dto.RegistrationVO registration = registrationService.get(itemId, userId);
        if (registration != null) {
            detail.setRegistered(true);
            detail.setRegistrationStatus(registration.getStatus());
            detail.setDepositAmount(registration.getDepositAmount());
        }
        return detail;
    }

    /**
     * 查看竞拍详情（面向商家）
     *
     * 仅拍品所有者可访问
     *
     * @param itemId     拍品ID
     * @param merchantId 商家ID
     * @return 拍卖详情VO
     */
    @Override
    public AuctionDetailVO getMerchantDetail(Long itemId, Long merchantId) {
        AuctionItem item = mustGet(itemId);
        requireOwner(item, merchantId);
        return overlayLiveState(toDetail(item));
    }

    /**
     * 某直播间下竞拍中的商品列表
     *
     * 按ID倒序返回，叠加Redis实时状态
     *
     * @param roomId 直播间ID
     * @return 拍卖详情列表
     */
    @Override
    public List<AuctionDetailVO> listByRoom(Long roomId) {
        List<AuctionDetailVO> details = cacheService.getOrLoad("cache:room:" + roomId + ":auctions",
                (Class<List<AuctionDetailVO>>) (Class<?>) List.class,
                Duration.ofSeconds(2),
                () -> auctionItemMapper.selectList(
                                new LambdaQueryWrapper<AuctionItem>()
                                        .eq(AuctionItem::getRoomId, roomId)
                                        .orderByDesc(AuctionItem::getId))
                        .stream().map(this::toDetail).collect(Collectors.toList()));
        return details.stream().map(this::overlayLiveState).collect(Collectors.toList());
    }

    /**
     * 分页查询我发布的竞拍
     *
     * @param merchantId 商家ID
     * @param page       页码
     * @param size       每页大小
     * @return 分页结果
     */
    @Override
    public IPage<AuctionDetailVO> pageMyAuctions(Long merchantId, int page, int size) {
        return auctionItemMapper.selectPage(new Page<>(page, size),
                        new LambdaQueryWrapper<AuctionItem>()
                                .eq(AuctionItem::getMerchantId, merchantId)
                                .orderByDesc(AuctionItem::getId))
                .convert(this::toDetail);
    }

    /**
     * 开始竞拍
     *
     * 状态流转：PENDING(1) → ACTIVE(2)
     *
     * 处理流程：
     *   1. 锁定拍品记录
     *   2. 校验权限
     *   3. 使用状态机计算开始/结束时间
     *   4. 更新数据库状态
     *   5. 事务提交后：
     *      - 加载报名用户列表
     *      - 初始化Redis状态
     *      - 发布状态变更事件
     *      - 广播拍卖开始消息
     *
     * @param itemId     拍品ID
     * @param merchantId 商家ID
     */
    @Override
    @Transactional
    public void startAuction(Long itemId, Long merchantId) {
        AuctionItem item = mustGetForUpdate(itemId);
        requireOwner(item, merchantId);
        int oldStatus = item.getStatus();
        stateMachine.start(item);
        int updated = auctionItemMapper.startIfPending(
                item.getId(), item.getStartTime(), item.getPlannedEndTime(), item.getActualEndTime());
        if (updated != 1) throw new BizException(409, "竞拍状态已变化，请刷新后重试");
        runAfterCommit(() -> {
            AuctionItem latest = auctionItemMapper.selectById(itemId);
            if (latest == null
                    || latest.getStatus() == null
                    || latest.getStatus() != AuctionStatus.ACTIVE.getCode()) {
                log.info("Skip active Redis initialization after status change: itemId={}",
                        itemId);
                return;
            }
            List<Long> registrantIds =
                    registrationService.listFrozenUserIds(itemId);
            invalidateAuctionCaches(latest);
            if (!redisBidAdjudicator.initializeAuction(latest, registrantIds)) {
                log.info("Redis preserved terminal state during active initialization: itemId={}",
                        itemId);
                return;
            }
            eventPublisher.publishEvent(new AuctionStatusChangeEvent(
                    this, latest.getId(), oldStatus, latest.getStatus(), null));
            broadcastAuctionEventSafely(latest, "STARTED");
        });
    }

    /**
     * 用户出价
     *
     * 核心竞拍流程：
     *   1. 校验requestId格式
     *   2. 调用Redis Lua脚本进行出价裁决
     *   3. 如果是新请求（非重复），广播出价结果
     *
     * Redis Lua脚本内部处理：
     *   - 幂等检查
     *   - 报名校验
     *   - 价格校验（最低加价、封顶价）
     *   - 延时处理
     *   - 更新状态
     *   - 发布事件
     *
     * @param itemId    拍品ID
     * @param userId    用户ID
     * @param amount    出价金额
     * @param requestId 请求ID（用于幂等）
     * @return 出价结果VO
     */
    @Override
    public BidResultVO placeBid(Long itemId, Long userId, BigDecimal amount, String requestId) {
        validateRequestId(requestId);
        if (!redisBidAdjudicator.isEnabled()) {
            throw bidServiceUnavailable();
        }
        RedisBidAdjudicationResult result;
        try {
            result = redisBidAdjudicator.adjudicate(
                    itemId, userId, amount, LocalDateTime.now(), requestId);
        } catch (BizException e) {
            throw e;
        } catch (RuntimeException e) {
            log.debug("Redis Lua 出价裁决不可用: itemId={}, userId={}", itemId, userId);
            throw bidServiceUnavailable();
        }
        if (!result.isDuplicate()) {
            broadcastAcceptedBid(result);
        }
        return BidResultVO.from(result);
    }

    /**
     * 结束竞拍
     *
     * 委托给结算服务处理：
     *   - 检查是否到期
     *   - 生成快照
     *   - 处理保证金
     *   - 生成订单
     *
     * @param itemId 拍品ID
     */
    @Override
    public void endAuction(Long itemId) {
        settlementService.settleDueAuction(itemId, LocalDateTime.now());
    }

    /**
     * 取消竞拍
     *
     * 分两种情况处理：
     *
     * 1. 待开始拍卖（PENDING）：
     *    - 直接取消数据库状态
     *    - 清理Redis状态
     *    - 发布取消事件
     *
     * 2. 活跃拍卖（ACTIVE）：
     *    - 先取消Redis状态（获取快照）
     *    - 持久化取消状态到数据库
     *    - 释放所有保证金
     *    - 发布取消事件
     *
     * @param itemId     拍品ID
     * @param merchantId 商家ID
     * @param reason     取消原因
     */
    @Override
    public void cancelAuction(Long itemId, Long merchantId, String reason) {
        PendingCancellationResult pendingResult =
                cancellationPersistenceService.cancelPendingIfPending(
                        itemId, merchantId, reason);
        if (pendingResult == PendingCancellationResult.TERMINAL) {
            return;
        }
        if (pendingResult == PendingCancellationResult.CANCELLED) {
            cleanPendingRedisBestEffort(itemId);
            publishCancellationSafely(
                    itemId, reason, AuctionStatus.PENDING.getCode());
            return;
        }

        RedisAuctionSnapshot cancelled = redisBidAdjudicator.cancelIfOpen(itemId);
        if (cancelled == null
                || cancelled.status() == null
                || cancelled.status() != AuctionStatus.CANCELLED.getCode()) {
            throw new BizException(409, "Live auction could not be cancelled");
        }
        cancellationPersistenceService.persistActiveCancellation(
                itemId, merchantId, reason, cancelled);
        publishCancellationSafely(
                itemId, reason, AuctionStatus.ACTIVE.getCode());
    }

    /**
     * 清理待开始拍卖的Redis状态（尽力而为）
     *
     * 数据库已取消但Redis可能还有残留
     * 失败不影响主流程，只记录警告日志
     *
     * @param itemId 拍品ID
     */
    private void cleanPendingRedisBestEffort(Long itemId) {
        try {
            redisBidAdjudicator.cancelIfOpen(itemId);
        } catch (RuntimeException e) {
            log.warn("Pending auction Redis cleanup failed after MySQL cancellation: itemId={}",
                    itemId, e);
        }
    }

    /**
     * 安全发布取消事件
     *
     * 包含缓存失效、事件发布、WebSocket广播
     * 任何一步失败都只记录日志，不影响主流程
     *
     * @param itemId    拍品ID
     * @param reason    取消原因
     * @param oldStatus 取消前状态
     */
    private void publishCancellationSafely(
            Long itemId, String reason, int oldStatus) {
        try {
            AuctionItem item = mustGet(itemId);
            item.setStatus(AuctionStatus.CANCELLED.getCode());
            item.setCancelReason(reason);
            invalidateAuctionCaches(item);
            eventPublisher.publishEvent(new AuctionStatusChangeEvent(
                    this, itemId, oldStatus,
                    AuctionStatus.CANCELLED.getCode(), null));
            broadcastAuctionEventSafely(item, "CANCELLED");
        } catch (RuntimeException e) {
            log.warn("Post-cancellation cache/event work failed: itemId={}",
                    itemId, e);
        }
    }

    /**
     * 广播已接受的出价
     *
     * 广播内容：
     *   - BID：出价更新（所有人可见）
     *   - DELAYED：延时通知（如果触发了延时）
     *   - SOLD：成交通知（如果达到封顶价）
     *   - OUTBID：被超越通知（只发给被超越的用户）
     *
     * @param result 出价裁决结果
     */
    private void broadcastAcceptedBid(RedisBidAdjudicationResult result) {
        try {
            BidUpdateMessage bidUpdate = new BidUpdateMessage();
            bidUpdate.setType("BID");
            bidUpdate.setPrice(result.getAmount());
            bidUpdate.setBidder(null);
            bidUpdate.setBidderId(result.getUserId());
            bidUpdate.setCount(result.getBidCount());
            bidUpdate.setItemId(result.getItemId());
            bidUpdate.setSold(result.isSold());
            bidUpdate.setStatus(result.isSold() ? 4 : 2);
            bidUpdate.setVersion(result.getVersion());
            broadcaster.broadcastBidUpdate(result.getRoomId(), bidUpdate);
            if (result.isDelayed()) {
                AuctionEventMessage delayed = new AuctionEventMessage();
                delayed.setEvent("DELAYED");
                delayed.setItemId(result.getItemId());
                delayed.setStatus(result.isSold() ? 4 : 2);
                delayed.setVersion(result.getVersion());
                if (result.getActualEndTime() != null) {
                    delayed.setNewEndTime(result.getActualEndTime().toString());
                }
                broadcaster.broadcastAuctionEvent(result.getRoomId(), delayed);
            }
            if (result.isSold()) {
                AuctionEventMessage sold = new AuctionEventMessage();
                sold.setEvent("SOLD");
                sold.setItemId(result.getItemId());
                sold.setStatus(4);
                sold.setVersion(result.getVersion());
                sold.setFinalPrice(result.getAmount());
                if (result.getActualEndTime() != null) {
                    sold.setNewEndTime(result.getActualEndTime().toString());
                }
                broadcaster.broadcastAuctionEvent(result.getRoomId(), sold);
            }
            if (result.getOldBidderId() != null
                    && !result.getOldBidderId().equals(result.getUserId())) {
                broadcaster.sendOutbidNotification(String.valueOf(result.getOldBidderId()),
                        new OutbidMessage("OUTBID", result.getAmount(),
                                result.getItemId(), result.getItemName()));
            }
        } catch (Exception e) {
            log.error("WS 广播失败: itemId={}", result.getItemId(), e);
        }
    }

    private String getUserNickSafely(Long userId) {
        User user = userMapper.selectById(userId);
        return user != null ? user.getNickname() : "用户" + userId;
    }

    /**
     * 安全广播拍卖事件
     *
     * 用于广播STARTED、CANCELLED等事件
     * 失败只记录日志，不影响主流程
     *
     * @param item  拍品
     * @param event 事件类型
     */
    private void broadcastAuctionEventSafely(AuctionItem item, String event) {
        try {
            AuctionEventMessage msg = new AuctionEventMessage();
            msg.setEvent(event);
            msg.setItemId(item.getId());
            if (item.getActualEndTime() != null) msg.setNewEndTime(item.getActualEndTime().toString());
            if (item.getStatus() == 4 && item.getWinnerId() != null) {
                msg.setWinner(getUserNickSafely(item.getWinnerId()));
                msg.setFinalPrice(item.getCurrentPrice());
            }
            broadcaster.broadcastAuctionEvent(item.getRoomId(), msg);
        } catch (Exception e) {
            log.error("WS 事件广播失败: itemId={}, event={}", item.getId(), event, e);
        }
    }

    /**
     * 使拍卖相关缓存失效
     *
     * 失效缓存：
     *   - cache:item:{itemId}
     *   - cache:room:{roomId}:auctions
     *   - cache:rooms:live
     *
     * @param item 拍品
     */
    private void invalidateAuctionCaches(AuctionItem item) {
        cacheService.invalidate("cache:item:" + item.getId());
        cacheService.invalidate("cache:room:" + item.getRoomId() + ":auctions");
        cacheService.invalidate("cache:rooms:live");
    }

    /**
     * 事务提交后执行操作
     *
     * 使用TransactionSynchronization的afterCommit回调
     * 确保事务成功提交后再执行副作用（如Redis初始化）
     *
     * @param action 要执行的动作
     */
    private void runAfterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private String toJsonArray(String images) {
        if (images == null || images.isBlank()) return "[]";
        String trimmed = images.trim();
        if (trimmed.startsWith("[")) return trimmed;
        return "[\"" + trimmed + "\"]";
    }

    /**
     * 叠加Redis实时状态到详情VO
     *
     * 仅对ACTIVE状态的拍卖有效
     * 如果Redis读取失败，只记录日志，返回数据库快照
     *
     * 覆盖字段：
     *   - currentPrice
     *   - currentBidderId
     *   - bidCount
     *   - actualEndTime
     *   - status
     *   - redisVersion
     *
     * @param detail 原始详情
     * @return 叠加实时状态后的详情
     */
    private AuctionDetailVO overlayLiveState(AuctionDetailVO detail) {
        if (detail == null || detail.getStatus() == null || detail.getStatus() != 2) {
            return detail;
        }
        RedisAuctionSnapshot snapshot;
        try {
            snapshot = redisBidAdjudicator.getSnapshot(detail.getId());
        } catch (RuntimeException e) {
            log.warn("读取竞拍实时状态失败，展示 MySQL 快照: itemId={}", detail.getId(), e);
            return detail;
        }
        if (snapshot == null) return detail;
        detail.setCurrentPrice(snapshot.currentPrice());
        detail.setCurrentBidderId(snapshot.currentBidderId());
        detail.setBidCount(snapshot.bidCount());
        detail.setActualEndTime(snapshot.actualEndTime());
        detail.setStatus(snapshot.status());
        detail.setRedisVersion(snapshot.version());
        return detail;
    }

    private AuctionDetailVO toDetail(AuctionItem item) {
        AuctionDetailVO detail = AuctionDetailVO.from(item);
        detail.setRegistrationCount(registrationService.count(item.getId()));
        return detail;
    }

    private boolean rulesChanged(AuctionItem item, BigDecimal startPrice, BigDecimal incrementAmount,
                                 BigDecimal maxPrice, Integer durationMinutes, Integer delaySeconds) {
        return moneyChanged(item.getStartPrice(), startPrice)
                || moneyChanged(item.getIncrementAmount(), incrementAmount)
                || moneyChanged(item.getMaxPrice(), maxPrice)
                || !Objects.equals(item.getDurationMinutes(), durationMinutes)
                || !Objects.equals(item.getDelaySeconds(), delaySeconds);
    }

    private boolean moneyChanged(BigDecimal persisted, BigDecimal requested) {
        if (persisted == null || requested == null) return persisted != requested;
        return persisted.compareTo(requested) != 0;
    }

    private AuctionItem requirePendingForUpdate(Long itemId, Long merchantId) {
        AuctionItem item = mustGetForUpdate(itemId);
        requireOwner(item, merchantId);
        if (item.getStatus() == null || item.getStatus() != 1) {
            throw new BizException(400, "只有待开始的竞拍可以修改规则");
        }
        return item;
    }

    private AuctionItem mustGetForUpdate(Long itemId) {
        AuctionItem item = auctionItemMapper.selectByIdForUpdate(itemId);
        if (item == null) throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        return item;
    }

    private void requireOwner(AuctionItem item, Long merchantId) {
        if (merchantId == null || !Objects.equals(item.getMerchantId(), merchantId)) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
    }

    private AuctionItem mustGet(Long itemId) {
        AuctionItem item = auctionItemMapper.selectById(itemId);
        if (item == null) throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        return item;
    }

    private void validateRequestId(String requestId) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) {
            throw new BizException(400, "requestId 不能为空且长度不能超过64");
        }
    }

    private BizException bidServiceUnavailable() {
        return new BizException(503, "竞拍服务暂不可用，请稍后重试");
    }
}
