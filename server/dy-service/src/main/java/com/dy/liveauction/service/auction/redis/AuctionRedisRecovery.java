package com.dy.liveauction.service.auction.redis;

import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 拍卖Redis数据恢复器 —— 应用启动时恢复Redis状态
 *
 * 功能说明：
 *   系统重启后，可能存在数据库有活跃拍卖但Redis状态丢失的情况
 *   此组件在应用启动时扫描数据库中的活跃拍卖
 *   恢复Redis中的状态数据
 *
 * 恢复策略：
 *   - 只恢复处于 OPEN/ACTIVE 状态的拍卖
 *   - 只恢复Redis中不存在的拍卖（initializeAuctionIfMissing）
 *   - 已达到终态（ENDED/SOLD/CANCELLED）的拍卖不恢复
 *
 * 处理流程：
 *   1. 扫描数据库中所有 OPEN/ACTIVE 状态的拍卖
 *   2. 检查Redis中是否已存在该拍卖的状态
 *   3. 若不存在，从数据库加载数据并初始化到Redis
 *   4. 同时恢复报名用户列表
 *   5. 检查消息流的积压情况（pending和deadletter）
 *
 * 日志输出：
 *   recoveryCompleted事件包含：
 *   - recoveredItems：成功恢复的拍品数
 *   - recoveredRegistrations：恢复的报名用户总数
 *   - failedItems：恢复失败的拍品数
 *   - pendingStream：待处理的消息数
 *   - deadLetters：死信消息数
 */
@Slf4j
@Component
public class AuctionRedisRecovery implements ApplicationRunner {

    private final AuctionItemMapper itemMapper;
    private final AuctionRegistrationService registrationService;
    private final RedisBidAdjudicator redisBidAdjudicator;
    private final String streamGroup;

    public AuctionRedisRecovery(
            AuctionItemMapper itemMapper,
            AuctionRegistrationService registrationService,
            RedisBidAdjudicator redisBidAdjudicator,
            @Value("${auction.bid.stream.group:auction-bid-persistence}")
            String streamGroup) {
        this.itemMapper = itemMapper;
        this.registrationService = registrationService;
        this.redisBidAdjudicator = redisBidAdjudicator;
        this.streamGroup = streamGroup;
    }

    /**
     * 应用启动时执行恢复
     *
     * 实现ApplicationRunner接口
     * 在所有Bean初始化完成后执行
     *
     * @param args 应用启动参数
     */
    @Override
    public void run(ApplicationArguments args) {
        RecoverySummary summary = recover();
        log.info(
                "Auction Redis recovery completed: recoveredItems={}, "
                        + "recoveredRegistrations={}, failedItems={}, "
                        + "pendingStream={}, deadLetters={}",
                summary.recoveredItems(),
                summary.recoveredRegistrations(),
                summary.failedItems(),
                summary.pendingStream(),
                summary.deadLetters());
    }

    /**
     * 执行Redis数据恢复
     *
     * 扫描数据库活跃拍卖，恢复到Redis
     *
     * @return 恢复结果统计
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

        long pendingStream = -1L;
        long deadLetters = -1L;
        try {
            RedisBidAdjudicator.Backlog backlog =
                    redisBidAdjudicator.getBacklog(streamGroup);
            pendingStream = backlog.pendingCount();
            deadLetters = backlog.deadLetterCount();
        } catch (RuntimeException exception) {
            log.warn("Auction Redis backlog inspection failed: reason={}",
                    exception.toString());
        }
        return new RecoverySummary(
                recoveredItems,
                recoveredRegistrations,
                failedItems,
                pendingStream,
                deadLetters);
    }

    /**
     * 恢复结果统计
     *
     * 记录本次恢复操作的各项指标
     */
    public record RecoverySummary(
            int recoveredItems,
            int recoveredRegistrations,
            int failedItems,
            long pendingStream,
            long deadLetters) {
    }
}
