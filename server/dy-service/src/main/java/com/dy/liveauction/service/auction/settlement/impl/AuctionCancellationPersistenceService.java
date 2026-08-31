package com.dy.liveauction.service.auction.settlement.impl;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.fund.DepositSettlementService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 取消拍品落库服务 — 将取消结果持久化并处理保证金解冻
 *
 * 按拍品状态拆两个入口：
 *   - PENDING 取消：直接 CAS 关单（无出价数据需保存）
 *   - ACTIVE 取消：Redis 已原子关拍后，将终态快照（价格/出价人/版本）落库
 * 两条路径都同事务释放全部报名保证金（releaseAll）
 */
@Service
@RequiredArgsConstructor
public class AuctionCancellationPersistenceService {

    /** PENDING 取消探测结果：CANCELLED=已取消；ACTIVE=需走 ACTIVE 路径；TERMINAL=已终态无需操作 */
    public enum PendingCancellationResult {
        CANCELLED,
        ACTIVE,
        TERMINAL
    }

    private final AuctionItemMapper auctionItemMapper;
    private final DepositSettlementService depositSettlementService;

    /**
     * 尝试以 PENDING 状态取消拍品（行锁 + CAS）
     *
     * 业务流程：
     *   1. 行锁加载拍品并校验归属
     *   2. PENDING → cancelPendingIfPending CAS 关单 + 释放全部保证金
     *   3. ACTIVE → 返回 ACTIVE 由调用方走 ACTIVE 取消路径
     *   4. 已终态 → 返回 TERMINAL（幂等，调用方直接返回）
     *
     * @param itemId     拍品ID
     * @param merchantId 商家ID
     * @param reason     取消原因
     * @return 探测结果
     */
    @Transactional
    public PendingCancellationResult cancelPendingIfPending(
            Long itemId, Long merchantId, String reason) {
        AuctionItem item = auctionItemMapper.selectByIdForUpdate(itemId);
        if (item == null) {
            throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        }
        requireOwner(item, merchantId);
        if (item.getStatus() != null && item.getStatus() == AuctionStatus.PENDING.getCode()) {
            int updated = auctionItemMapper.cancelPendingIfPending(itemId, reason);
            if (updated != 1) {
                throw new BizException(409, "Auction status changed while cancelling");
            }
            depositSettlementService.releaseAll(itemId, "AUCTION_CANCELLED");
            return PendingCancellationResult.CANCELLED;
        }
        if (item.getStatus() != null && item.getStatus() == AuctionStatus.ACTIVE.getCode()) {
            return PendingCancellationResult.ACTIVE;
        }
        if (isTerminal(item.getStatus())) {
            return PendingCancellationResult.TERMINAL;
        }
        throw new BizException(409, "Auction has an invalid status");
    }

    /**
     * 持久化 ACTIVE 拍品的取消结果（前置条件：Redis 侧已 cancelIfOpen 成功）
     *
     * 业务流程：
     *   1. 行锁加载拍品并校验归属
     *   2. 已 CANCELLED → 幂等返回；其他终态/非 ACTIVE → 409
     *   3. 校验 Redis 快照确为 CANCELLED 终态
     *   4. cancelOpenFromSnapshot CAS 落库终态快照（携带实时价格/出价数/版本）
     *   5. 释放全部报名保证金
     *
     * 关键设计：快照版本随 CAS 写入 DB，保证与 Redis 裁决结果一致
     *
     * @param itemId        拍品ID
     * @param merchantId    商家ID
     * @param reason        取消原因
     * @param redisSnapshot Redis 取消后的终态快照
     */
    @Transactional
    public void persistActiveCancellation(
            Long itemId, Long merchantId, String reason,
            RedisAuctionSnapshot redisSnapshot) {
        AuctionItem item = auctionItemMapper.selectByIdForUpdate(itemId);
        if (item == null) {
            throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        }
        requireOwner(item, merchantId);
        if (item.getStatus() != null
                && item.getStatus() == AuctionStatus.CANCELLED.getCode()) {
            return;
        }
        if (isTerminal(item.getStatus())) {
            throw new BizException(409, "Auction reached a different terminal status");
        }
        if (item.getStatus() == null
                || item.getStatus() != AuctionStatus.ACTIVE.getCode()) {
            throw new BizException(409, "Auction is no longer active");
        }
        if (redisSnapshot == null
                || redisSnapshot.status() == null
                || redisSnapshot.status() != AuctionStatus.CANCELLED.getCode()
                || redisSnapshot.version() == null) {
            throw new BizException(409, "Live auction was not cancelled in Redis");
        }
        int updated = auctionItemMapper.cancelOpenFromSnapshot(
                itemId,
                reason,
                redisSnapshot.currentPrice(),
                redisSnapshot.currentBidderId(),
                redisSnapshot.bidCount(),
                redisSnapshot.actualEndTime(),
                redisSnapshot.version());
        if (updated != 1) {
            throw new BizException(409, "Auction final snapshot was not persisted");
        }
        depositSettlementService.releaseAll(itemId, "AUCTION_CANCELLED");
    }

    /**
     * 判断是否终态（流拍/成交/取消）
     *
     * @param status 状态码
     * @return true=终态
     */
    private boolean isTerminal(Integer status) {
        return status != null && (status == AuctionStatus.ENDED.getCode()
                || status == AuctionStatus.SOLD.getCode()
                || status == AuctionStatus.CANCELLED.getCode());
    }

    /**
     * 校验拍品归属商家，否则抛 403
     *
     * @param item       拍品实体
     * @param merchantId 商家ID
     */
    private void requireOwner(AuctionItem item, Long merchantId) {
        if (merchantId == null || !merchantId.equals(item.getMerchantId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
    }
}
