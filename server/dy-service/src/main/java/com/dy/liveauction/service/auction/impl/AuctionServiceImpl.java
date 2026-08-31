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

/**
 * 竞拍核心服务实现 — 拍品全生命周期编排 + 出价统一入口
 *
 * 核心设计：
 *   1. 状态流转：所有状态变更走状态机校验 + Mapper CAS（UPDATE ... WHERE 旧状态），
 *      影响行数=1 才代表抢到状态，天然防并发覆盖
 *   2. Redis/MySQL 一致性：写库事务提交后（runAfterCommit）才初始化/清理 Redis，
 *      避免事务回滚但 Redis 已写入的不一致
 *   3. 出价裁决：Redis Lua 是唯一裁决方，Redis 不可用时返回 503 拒绝出价（不降级 DB）
 *   4. 读路径优化：详情页用 Redis 实时快照（价格/出价数/结束时间）覆盖 MySQL 静态字段
 *   5. 副作用解耦：状态变更通过 Spring Event 广播，WS 推送失败不影响主流程
 */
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
     *   - 提交后重查确认仍为 PENDING，若期间状态已变化则跳过初始化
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

        AuctionItem item = new AuctionItem();// 没有幂等处理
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
            if (!redisBidAdjudicator.initializeAuction(latest, List.of())) {//没有初始化失败策略，可以加try catch或者定时任务补偿
                log.info("Redis preserved terminal state during pending initialization: itemId={}",
                        item.getId());
            }
        });
        return item;
    }

    /**
     * 修改未开始的拍品规则
     *
     * 业务流程：
     *   1. 行锁加载拍品，校验归属且状态必须为 PENDING
     *   2. 请求未传的字段保留原值（部分更新语义），重新校验规则合法性
     *   3. 已有用户报名且规则（价格/时长/延时）变化 → 409 拒绝
     *   4. 更新 DB，事务提交后失效缓存
     *
     * 关键设计：
     *   - 报名后锁规则：防止已冻结保证金的用户面对规则变化
     *   - SELECT ... FOR UPDATE 防止与 startAuction 并发修改
     *
     * @param itemId     拍品ID
     * @param merchantId 商家ID（归属校验）
     * @param req        新的规则配置（字段可缺省，缺省保留原值）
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
     * 查看拍品详情（匿名视角）
     *
     * 业务流程：
     *   1. Redis 缓存 2 秒短 TTL（Cache-Aside）挡 DB 读压力
     *   2. overlayLiveState 用 Redis 快照覆盖实时字段
     *
     * @param itemId 拍品ID
     * @return 拍品详情 VO
     */
    @Override
    public AuctionDetailVO getDetail(Long itemId) {
        AuctionDetailVO detail = cacheService.getOrLoad("cache:item:" + itemId,
                AuctionDetailVO.class, Duration.ofSeconds(2),
                () -> toDetail(mustGet(itemId)));
        return enrichBidderNames(overlayLiveState(detail));
    }

    /**
     * 商家视角查看自己的拍品详情（含归属校验，不走缓存）
     *
     * @param itemId     拍品ID
     * @param merchantId 商家ID
     * @return 拍品详情 VO
     */
    @Override
    public AuctionDetailVO getMerchantDetail(Long itemId, Long merchantId) {
        AuctionItem item = mustGet(itemId);
        requireOwner(item, merchantId);
        return enrichBidderNames(overlayLiveState(toDetail(item)));
    }
    /**
     * 列出直播间内全部拍品（按 ID 倒序），Redis 缓存 2 秒短 TTL + 实时状态覆盖
     *
     * @param roomId 直播间ID
     * @return 拍品详情列表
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
        return details.stream()
                .map(this::overlayLiveState)
                .map(this::enrichBidderNames)
                .collect(Collectors.toList());
    }

    /**
     * 分页查询商家自己的拍品（管理后台列表页）
     *
     * @param merchantId 商家ID
     * @param page       页码（从 1 开始）
     * @param size       每页条数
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
     * 开始竞拍（PENDING → ACTIVE）
     *
     * 业务流程：
     *   1. 行锁加载拍品并校验归属（SELECT ... FOR UPDATE）
     *   2. 状态机计算 startTime/plannedEndTime，CAS 更新（startIfPending）
     *   3. 事务提交后：加载已报名用户列表 → 初始化 Redis（写入报名白名单）
     *   4. 发布 AuctionStatusChangeEvent + WS 广播 STARTED
     *
     * 关键设计：
     *   - CAS 影响行数!=1 直接抛 409，防止并发重复开拍
     *   - 报名用户 ID 随初始化写入 Redis，出价时校验报名资格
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
     * 取消竞拍 — 按当前状态双路径处理
     *
     * 业务流程：
     *   1. 先尝试 PENDING 取消：cancelPendingIfPending CAS 关单
     *      - 已是终态 → 直接返回（幂等）；取消成功 → 清理 Redis + 发事件
     *   2. 非 PENDING 走 ACTIVE 路径：Redis Lua cancelIfOpen 原子关拍
     *      （Redis 侧先置 CANCELLED，杜绝关拍瞬间仍接受出价）
     *   3. persistActiveCancellation 将取消结果与保证金处理落库
     *   4. 发布状态变更事件 + WS 广播 CANCELLED
     *
     * 关键设计：
     *   - ACTIVE 取消先 Redis 后 MySQL：Redis 是出价裁决方，先关闸再落库
     *   - 后续广播/事件失败不回滚取消结果（best-effort）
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
     * 尽力清理 PENDING 拍品在 Redis 中的残留状态，失败仅告警不影响取消结果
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
     * 取消成功后的副作用：失效缓存 + 发布状态变更事件 + WS 广播
     * 任何一步失败仅记录日志，不影响已完成的取消
     *
     * @param itemId    拍品ID
     * @param reason    取消原因
     * @param oldStatus 取消前状态码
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
     * 结束竞拍 — 委托结算服务处理到期拍品（成交判定 + 订单生成 + 保证金抵扣）
     *
     * @param itemId 拍品ID
     */
    @Override
    public void endAuction(Long itemId) {
        settlementService.settleDueAuction(itemId, LocalDateTime.now());
    }

    /**
     * 用户出价 — 唯一裁决入口（REST 与 WS 共用）
     *
     * 业务流程：
     *   1. 校验 requestId 合法性（幂等前提）
     *   2. Redis Lua 开关关闭 → 503
     *   3. Redis Lua 脚本原子裁决（报名校验/加价校验/延时/封顶成交/落库事件入队）
     *   4. 非重复请求才做 WS 广播（重复请求只返回幂等结果）
     *
     * 关键设计：
     *   - Redis 是唯一裁决方：Redis 异常一律 503 拒绝，不降级到 DB 兜底，
     *     避免双裁决路径产生价格不一致
     *   - 幂等由 Redis 侧 requestId 去重表 + DB 唯一键双重保证
     *
     * @param itemId    拍品ID
     * @param userId    出价用户ID
     * @param amount    出价金额
     * @param requestId 幂等请求号
     * @return 出价结果 VO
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
     * 校验幂等请求号：非空且长度 ≤ 64
     *
     * @param requestId 请求号
     */
    private void validateRequestId(String requestId) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 64) {
            throw new BizException(400, "requestId 不能为空且长度不能超过64");
        }
    }

    /**
     * 构造出价服务不可用异常（503）
     *
     * @return 业务异常
     */
    private BizException bidServiceUnavailable() {
        return new BizException(503, "竞拍服务暂不可用，请稍后重试");
    }

    /**
     * 出价成功后的 WS 广播（失败仅记日志，不影响出价结果）
     *
     * 广播内容：
     *   1. BID：最新价格/出价数/版本号（status: 2=进行中 4=已成交）
     *   2. DELAYED：触发出价延时，附带新结束时间
     *   3. SOLD：触发封顶价成交
     *   4. OUTBID：定向推送给被超越的前任最高出价人
     *
     * @param result Redis Lua 裁决结果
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

    /**
     * 安全获取用户昵称，查不到时降级为“用户+ID”
     *
     * @param userId 用户ID
     * @return 昵称字符串
     */
    private String getUserNickSafely(Long userId) {
        User user = userMapper.selectById(userId);
        return user != null ? user.getNickname() : "用户" + userId;
    }

    /**
     * 广播拍品生命周期事件（STARTED/CANCELLED 等），成交时附带中标人与成交价
     * 广播失败仅记日志
     *
     * @param item  拍品实体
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
     * 失效拍品相关缓存：详情、直播间拍品列表、开播中直播间列表
     *
     * @param item 拍品实体
     */
    private void invalidateAuctionCaches(AuctionItem item) {
        cacheService.invalidate("cache:item:" + item.getId());
        cacheService.invalidate("cache:room:" + item.getRoomId() + ":auctions");
        cacheService.invalidate("cache:rooms:live");
    }

    /**
     * 事务提交后执行副作用（Redis 初始化/缓存失效/事件广播）
     * 无事务环境时立即执行（兼容非事务调用）
     *
     * 关键设计：保证 DB 已持久化才触发 Redis/广播，避免回滚后残留脏状态
     *
     * @param action 待执行动作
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

    /**
     * 图片字段归一化为 JSON 数组字符串：空→[]，单 URL 包装为数组
     *
     * @param images 原始图片字段
     * @return JSON 数组字符串
     */
    private String toJsonArray(String images) {
        if (images == null || images.isBlank()) return "[]";
        String trimmed = images.trim();
        if (trimmed.startsWith("[")) return trimmed;
        return "[\"" + trimmed + "\"]";
    }

    /**
     * 用户视角查看拍品详情（带报名状态）
     *
     * 业务流程：
     *   1. 加载详情并覆盖实时状态
     *   2. 已登录时补充当前用户的报名状态/保证金金额
     *
     * @param itemId 拍品ID
     * @param userId 用户ID（可为 null，匿名不查报名）
     * @return 拍品详情 VO
     */
    @Override
    public AuctionDetailVO getDetail(Long itemId, Long userId) {
        AuctionDetailVO detail = enrichBidderNames(overlayLiveState(toDetail(mustGet(itemId))));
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
     * 用 Redis 实时快照覆盖 MySQL 静态字段（仅对 ACTIVE 拍品生效）
     *
     * 关键设计：
     *   - 只覆盖价格/当前出价人/出价数/结束时间/状态/版本号，规则字段仍来自 DB
     *   - Redis 读失败时降级展示 MySQL 数据，不阻断详情页
     *
     * @param detail 基于 DB 构造的详情 VO
     * @return 覆盖实时状态后的详情 VO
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

    /**
     * 实体转详情 VO，附带报名人数
     *
     * @param item 拍品实体
     * @return 详情 VO
     */
    private AuctionDetailVO toDetail(AuctionItem item) {
        AuctionDetailVO detail = AuctionDetailVO.from(item);
        detail.setRegistrationCount(registrationService.count(item.getId()));
        return detail;
    }

    /**
     * 补充当前领先者和最终胜者的展示名称。
     *
     * Redis 可能在详情读取时覆盖当前出价人，因此必须在实时状态覆盖之后再解析名称。
     * 找不到用户记录时保留可读的 ID，避免商家看到空白的胜者信息。
     */
    private AuctionDetailVO enrichBidderNames(AuctionDetailVO detail) {
        if (detail == null) return null;

        Long currentBidderId = detail.getCurrentBidderId();
        String currentBidderName = null;
        if (currentBidderId != null) {
            currentBidderName = userDisplayName(currentBidderId);
            detail.setCurrentBidderName(currentBidderName);
        } else {
            detail.setCurrentBidderName(null);
        }

        Long winnerId = detail.getWinnerId();
        if (detail.getStatus() != null && detail.getStatus() == AuctionStatus.SOLD.getCode()
                && winnerId == null) {
            // 兼容历史数据：部分旧记录只持久化了 currentBidderId。
            winnerId = currentBidderId;
            detail.setWinnerId(winnerId);
        }
        if (winnerId != null) {
            detail.setWinnerName(Objects.equals(winnerId, currentBidderId)
                    ? currentBidderName
                    : userDisplayName(winnerId));
        } else {
            detail.setWinnerName(null);
        }
        return detail;
    }

    private String userDisplayName(Long userId) {
        User user = userMapper.selectById(userId);
        if (user != null) {
            if (user.getNickname() != null && !user.getNickname().isBlank()) {
                return user.getNickname();
            }
            if (user.getUsername() != null && !user.getUsername().isBlank()) {
                return user.getUsername();
            }
        }
        return "用户 #" + userId;
    }

    /**
     * 判断修改请求是否改变了竞拍规则（起拍价/加价幅度/封顶价/时长/延时）
     *
     * @param item            原拍品
     * @param startPrice      新起拍价
     * @param incrementAmount 新加价幅度
     * @param maxPrice        新封顶价
     * @param durationMinutes 新时长
     * @param delaySeconds    新延时
     * @return true=规则有变化
     */
    private boolean rulesChanged(AuctionItem item, BigDecimal startPrice, BigDecimal incrementAmount,
                                 BigDecimal maxPrice, Integer durationMinutes, Integer delaySeconds) {
        return moneyChanged(item.getStartPrice(), startPrice)
                || moneyChanged(item.getIncrementAmount(), incrementAmount)
                || moneyChanged(item.getMaxPrice(), maxPrice)
                || !Objects.equals(item.getDurationMinutes(), durationMinutes)
                || !Objects.equals(item.getDelaySeconds(), delaySeconds);
    }

    /**
     * 金额比较（compareTo 忽略尾部 0 差异，如 10.00 vs 10）
     *
     * @param persisted DB 中的金额
     * @param requested 请求金额
     * @return true=金额发生变化
     */
    private boolean moneyChanged(BigDecimal persisted, BigDecimal requested) {
        if (persisted == null || requested == null) return persisted != requested;
        return persisted.compareTo(requested) != 0;
    }

    /**
     * 行锁加载拍品并校验：归属当前商家 + 状态必须为 PENDING
     *
     * @param itemId     拍品ID
     * @param merchantId 商家ID
     * @return 行锁中的拍品实体
     */
    private AuctionItem requirePendingForUpdate(Long itemId, Long merchantId) {
        AuctionItem item = mustGetForUpdate(itemId);
        requireOwner(item, merchantId);
        if (item.getStatus() == null || item.getStatus() != 1) {
            throw new BizException(400, "只有待开始的竞拍可以修改规则");
        }
        return item;
    }

    /**
     * SELECT ... FOR UPDATE 行锁加载拍品，不存在抛 404（需在事务内调用）
     *
     * @param itemId 拍品ID
     * @return 加锁的拍品实体
     */
    private AuctionItem mustGetForUpdate(Long itemId) {
        AuctionItem item = auctionItemMapper.selectByIdForUpdate(itemId);
        if (item == null) throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        return item;
    }

    /**
     * 校验拍品归属当前商家，否则抛 403
     *
     * @param item       拍品实体
     * @param merchantId 商家ID
     */
    private void requireOwner(AuctionItem item, Long merchantId) {
        if (merchantId == null || !Objects.equals(item.getMerchantId(), merchantId)) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
    }

    /**
     * 普通加载拍品，不存在抛 404
     *
     * @param itemId 拍品ID
     * @return 拍品实体
     */
    private AuctionItem mustGet(Long itemId) {
        AuctionItem item = auctionItemMapper.selectById(itemId);
        if (item == null) throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        return item;
    }
}
