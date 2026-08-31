package com.dy.liveauction.service.auction.settlement.impl;

import com.dy.liveauction.common.enums.AuctionStatus;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.AuctionRegistrationMapper;
import com.dy.liveauction.service.auction.redis.RedisAuctionSnapshot;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import com.dy.liveauction.service.fund.DepositSettlementService;
import com.dy.liveauction.service.order.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

/**
 * 竞拍结算服务实现 — 到期关拍 + 成交判定 + 保证金处置 + 订单生成
 *
 * 关键设计：
 *   1. Redis 先原子关拍（closeIfDue），拿到终态快照才落库；
 *      未到期/已关拍返回 null，天然幂等
 *   2. DB 已终态时二次校验：与 Redis 终态一致→幂等返回；不一致→409
 *   3. finalizeOpenFromSnapshot CAS 落库终态快照（带版本条件），失败抛 409
 *   4. 成交：校验中标人的 FROZEN 报名与保证金合法→释放未中标者→创建结算订单
 *      （订单内完成保证金抵扣）；流拍：释放全部报名保证金
 */
@Service
@RequiredArgsConstructor
public class AuctionSettlementServiceImpl implements AuctionSettlementService {

    private final RedisBidAdjudicator redisBidAdjudicator;
    private final AuctionItemMapper auctionItemMapper;
    private final AuctionRegistrationMapper registrationMapper;
    private final DepositSettlementService depositSettlementService;
    private final OrderService orderService;

    /**
     * 结算到期拍品（事务内完成全部落库动作）
     *
     * 业务流程：
     *   1. Redis closeIfDue 原子关拍，未到期返回 null
     *   2. 行锁加载拍品；已终态时幂等返回或报冲突
     *   3. 成交时校验中标人报名合法性（FROZEN 状态 + 保证金 ≤ 成交价）
     *   4. CAS 落库终态快照（版本保护）
     *   5. 流拍→释放全部保证金；成交→释放未中标者 + 创建结算订单
     *
     * @param itemId    拍品ID
     * @param settledAt 结算时刻
     * @return 成交订单；流拍/未到期返回 null
     */
    @Override
    @Transactional
    public Order settleDueAuction(Long itemId, LocalDateTime settledAt) {
        RedisAuctionSnapshot snapshot = redisBidAdjudicator.closeIfDue(
                itemId, settledAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
        if (snapshot == null) {
            return null;
        }
        if (!isSettlementStatus(snapshot.status())) {
            return null;
        }

        AuctionItem item = auctionItemMapper.selectByIdForUpdate(itemId);
        if (item == null) {
            throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        }
        if (isTerminal(item.getStatus())) {
            if (item.getStatus().equals(snapshot.status())) {
                return item.getStatus() == AuctionStatus.SOLD.getCode()
                        ? orderService.findByItemId(itemId) : null;
            }
            throw new BizException(409, "Auction reached a different terminal status");
        }

        List<AuctionRegistration> frozen =
                registrationMapper.selectFrozenByItem(itemId);
        AuctionRegistration winner = null;
        if (snapshot.status() == AuctionStatus.SOLD.getCode()) {
            winner = requireWinner(snapshot, frozen);
        }

        if (snapshot.version() == null) {
            throw new BizException(500, "Missing Redis settlement version");
        }
        int updated = auctionItemMapper.finalizeOpenFromSnapshot(
                itemId,
                snapshot.status(),
                snapshot.status() == AuctionStatus.SOLD.getCode()
                        ? snapshot.currentBidderId() : null,
                snapshot.currentPrice(),
                snapshot.currentBidderId(),
                snapshot.bidCount(),
                snapshot.actualEndTime(),
                snapshot.version());
        if (updated != 1) {
            throw new BizException(409, "Auction final snapshot was not persisted");
        }
        applyFinalSnapshot(item, snapshot);

        if (snapshot.status() == AuctionStatus.ENDED.getCode()) {
            depositSettlementService.releaseAll(itemId, "AUCTION_UNSOLD");
            return null;
        }
        depositSettlementService.releaseLosers(
                itemId, snapshot.currentBidderId(), "AUCTION_LOST");
        return orderService.createSettlementOrder(item, winner, settledAt);
    }

    /**
     * 校验成交快照与中标人报名的合法性：
     * 出价人/价格非空且格式合法、存在 FROZEN 状态报名、保证金不超成交价
     *
     * @param snapshot Redis 终态快照
     * @param frozen   当前冻结中的报名列表
     * @return 中标人的报名记录
     */
    private AuctionRegistration requireWinner(
            RedisAuctionSnapshot snapshot,
            List<AuctionRegistration> frozen) {
        if (snapshot.currentBidderId() == null
                || snapshot.currentPrice() == null
                || snapshot.currentPrice().scale() > 2
                || snapshot.currentPrice().signum() < 0) {
            throw new BizException(500, "Invalid winner snapshot");
        }
        AuctionRegistration winner = frozen.stream()
                .filter(registration -> snapshot.currentBidderId()
                        .equals(registration.getUserId()))
                .filter(registration -> registration.getStatus() != null
                        && registration.getStatus()
                        == RegistrationStatus.FROZEN.getCode())
                .findFirst()
                .orElseThrow(() -> new BizException(
                        500, "Frozen winner registration not found"));
        BigDecimal deposit = winner.getDepositAmount();
        if (deposit == null
                || deposit.scale() > 2
                || deposit.signum() < 0
                || deposit.compareTo(snapshot.currentPrice()) > 0) {
            throw new BizException(500, "Invalid winner deposit amount");
        }
        return winner;
    }

    /**
     * 将终态快照应用到内存实体（供后续创建订单时使用最新字段）
     *
     * @param item     拍品实体
     * @param snapshot Redis 终态快照
     */
    private void applyFinalSnapshot(
            AuctionItem item, RedisAuctionSnapshot snapshot) {
        item.setCurrentPrice(snapshot.currentPrice());
        item.setCurrentBidderId(snapshot.currentBidderId());
        item.setBidCount(snapshot.bidCount());
        item.setActualEndTime(snapshot.actualEndTime());
        item.setRedisVersion(snapshot.version());
        item.setStatus(snapshot.status());
        item.setWinnerId(snapshot.status() == AuctionStatus.SOLD.getCode()
                ? snapshot.currentBidderId() : null);
    }

    /**
     * 判断是否可结算状态（流拍/成交，不含取消）
     *
     * @param status 状态码
     * @return true=可结算
     */
    private boolean isSettlementStatus(Integer status) {
        return status != null && (status == AuctionStatus.ENDED.getCode()
                || status == AuctionStatus.SOLD.getCode());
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
}
