package com.dy.liveauction.service.auction.redis;

import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Redis 状态崩溃恢复器 — 应用启动时自动重建丢失的竞拍实时状态
 *
 * 恢复策略：
 *   1. 扫描 MySQL 中所有未终态拍品（selectOpenAuctions）
 *   2. Redis 已有状态的跳过；丢失的用 DB + 报名数据重建（RECOVER_MISSING 模式）
 *   3. 双重保护：hasState 预检 + Lua 脚本内 EXISTS 复检，绝不覆盖存活状态
 *   4. 同时上报 RabbitMQ 发布前的 Redis Outbox 积压，供启动日志监控
 *
 * 恢复数据源：MySQL 是事实源（价格/状态/结束时间），Redis 只是裁决加速器
 */
@Slf4j
@Component
public class AuctionRedisRecovery implements ApplicationRunner {

    private final AuctionItemMapper itemMapper;
    private final AuctionRegistrationService registrationService;
    private final RedisBidAdjudicator redisBidAdjudicator;

    /**
     * 构造恢复器
     *
     * @param itemMapper          拍品 Mapper
     * @param registrationService 报名服务（提供已冻结保证金用户名单）
     * @param redisBidAdjudicator Redis 裁决器
     */
    public AuctionRedisRecovery(
            AuctionItemMapper itemMapper,
            AuctionRegistrationService registrationService,
            RedisBidAdjudicator redisBidAdjudicator) {
        this.itemMapper = itemMapper;
        this.registrationService = registrationService;
        this.redisBidAdjudicator = redisBidAdjudicator;
    }

    /**
     * 应用启动钩子：执行恢复并输出摘要日志
     *
     * @param args 启动参数
     */
    @Override
    public void run(ApplicationArguments args) {
        RecoverySummary summary = recover();
        log.info(
                "Auction Redis recovery completed: recoveredItems={}, "
                        + "recoveredRegistrations={}, failedItems={}, "
                        + "pendingRabbitOutbox={}",
                summary.recoveredItems(),
                summary.recoveredRegistrations(),
                summary.failedItems(),
                summary.pendingOutbox());
    }

    /**
     * 执行恢复：逐个拍品重建，单个失败不阻断其他拍品（fail-soft）
     *
     * 业务流程：
     *   1. 遍历未终态拍品，hasState 预检跳过存活状态
     *   2. 加载已报名用户名单，initializeAuctionIfMissing 重建
     *   3. 统计 Redis Outbox 积压（失败记 -1 不阻断）
     *
     * @return 恢复摘要
     */
    public RecoverySummary recover() {
        int recoveredItems = 0;
        int recoveredRegistrations = 0;
        int failedItems = 0;

        for (AuctionItem item : itemMapper.selectOpenAuctions()) {
            try {
                if (redisBidAdjudicator.hasState(item.getId())) {
                    continue;
                }
                List<Long> registrantIds =
                        registrationService.listFrozenUserIds(item.getId());
                if (redisBidAdjudicator.initializeAuctionIfMissing(
                        item, registrantIds)) {
                    recoveredItems++;
                    recoveredRegistrations += registrantIds.size();
                }
            } catch (RuntimeException exception) {
                failedItems++;
                log.warn(
                        "Auction Redis recovery failed: itemId={}, reason={}",
                        item.getId(),
                        exception.toString());
            }
        }

        long pendingOutbox = -1L;
        try {
            RedisBidAdjudicator.Backlog backlog =
                    redisBidAdjudicator.getBacklog();
            pendingOutbox = backlog.pendingCount();
        } catch (RuntimeException exception) {
            log.warn("Auction Redis backlog inspection failed: reason={}",
                    exception.toString());
        }
        return new RecoverySummary(
                recoveredItems,
                recoveredRegistrations,
                failedItems,
                pendingOutbox);
    }

    /**
     * 恢复摘要：重建拍品数/恢复报名数/失败数/RabbitMQ 发布前 Outbox 积压数
     */
    public record RecoverySummary(
            int recoveredItems,
            int recoveredRegistrations,
            int failedItems,
            long pendingOutbox) {
    }
}
