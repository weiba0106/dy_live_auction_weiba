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

@Service
@RequiredArgsConstructor
public class AuctionCancellationPersistenceService {

    public enum PendingCancellationResult {
        CANCELLED,
        ACTIVE,
        TERMINAL
    }

    private final AuctionItemMapper auctionItemMapper;
    private final DepositSettlementService depositSettlementService;

    /**
     * 取消待开始状态的拍卖（未上拍的拍卖）
     *
     * 适用场景：
     *   商家在拍卖开始前反悔，此时拍卖尚处于 PENDING 状态
     *   直接撤销，无需考虑Redis状态，因为拍卖尚未开始
     *
     * 状态流转：
     *   PENDING → CANCELLED（成功取消）
     *   ACTIVE → 返回 ACTIVE（需使用 persistActiveCancellation）
     *   其他终态 → 返回 TERMINAL
     *
     * @param itemId     拍品ID
     * @param merchantId 商家ID（用于权限校验）
     * @param reason     取消原因
     * @return 取消结果枚举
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
     * 持久化活跃拍卖的取消状态（已上拍的拍卖）
     *
     * 适用场景：
     *   拍卖正在进行中（ACTIVE）或已结束但未落槌时，商家取消拍卖
     *   此时需要在Redis和数据库两侧同时处理
     *
     * 处理流程：
     *   1. 锁定拍品记录（selectByIdForUpdate）
     *   2. 校验权限（只有商家自己）
     *   3. 幂等检查（已是 CANCELLED 则直接返回）
     *   4. 校验终态冲突（已 ENDED/SOLD 则抛异常）
     *   5. 校验Redis快照（确保Redis侧已是取消状态）
     *   6. 乐观锁更新（version必须匹配）
     *   7. 释放所有参与者的保证金
     *
     * 数据一致性保证：
     *   - Redis先取消，数据库后持久化
     *   - 数据库使用乐观锁（version）防止并发覆盖
     *   - 两阶段操作：先Redis再DB，最终一致性
     *
     * @param itemId         拍品ID
     * @param merchantId     商家ID（用于权限校验）
     * @param reason         取消原因
     * @param redisSnapshot  Redis侧的拍卖快照（包含最终价格、胜者等信息）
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
     * 判断拍卖状态是否为终态
     *
     * 终态说明：
     *   - ENDED：正常结束（无人出价或流拍）
     *   - SOLD：成功售出（有人出价且竞拍结束）
     *   - CANCELLED：已取消
     *
     * 终态特征：不可逆转，拍卖不会再发生变化
     *
     * @param status 拍卖状态码
     * @return 是否为终态
     */
    private boolean isTerminal(Integer status) {
        return status != null && (status == AuctionStatus.ENDED.getCode()
                || status == AuctionStatus.SOLD.getCode()
                || status == AuctionStatus.CANCELLED.getCode());
    }

    /**
     * 校验商家是否为拍品所有者
     *
     * 安全目的：
     *   防止恶意用户取消他人的拍卖
     *   只有拍品所有者（商家）才有权限取消自己的拍卖
     *
     * @param item       拍品实体
     * @param merchantId 待校验的商家ID
     * @throws BizException 如果校验失败（权限不足）
     */
    private void requireOwner(AuctionItem item, Long merchantId) {
        if (merchantId == null || !merchantId.equals(item.getMerchantId())) {
            throw new BizException(ErrorCode.FORBIDDEN);
        }
    }
}
