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

@Service
@RequiredArgsConstructor
public class AuctionSettlementServiceImpl implements AuctionSettlementService {

    private final RedisBidAdjudicator redisBidAdjudicator;
    private final AuctionItemMapper auctionItemMapper;
    private final AuctionRegistrationMapper registrationMapper;
    private final DepositSettlementService depositSettlementService;
    private final OrderService orderService;

    /**
     * 结算到期的拍卖
     *
     * 触发时机：
     *   定时任务扫描到拍卖已到期（endTime <= 当前时间）
     *   调用此方法完成拍卖的最终结算
     *
     * 处理流程：
     *   1. Redis侧关闭拍卖，获取最终快照（closeIfDue）
     *   2. 校验快照状态（必须是 ENDED 或 SOLD）
     *   3. 锁定拍品记录（selectByIdForUpdate）
     *   4. 幂等检查（已是终态则直接返回）
     *   5. 如果是 SOLD，校验胜者信息并生成订单
     *   6. 乐观锁更新拍品到终态
     *   7. 应用快照到内存中的 item 对象
     *   8. 根据结果处理保证金：
     *      - ENDED：释放所有保证金（AUCTION_UNSOLD）
     *      - SOLD：退还失败者保证金，胜者保证金转入订单（AUCTION_LOST）
     *   9. 返回生成的订单（如果有）
     *
     * 数据一致性保证：
     *   - Redis先关闭，数据库后持久化（两阶段提交）
     *   - 使用乐观锁（version）防止并发覆盖
     *   - 定时任务单节点执行，避免重复结算
     *
     * @param itemId     拍品ID
     * @param settledAt  结算时间（定时任务触发时间）
     * @return 生成的订单实体（仅 SOLD 状态有订单），其他情况返回 null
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
     * 校验拍卖胜者信息的合法性
     *
     * 校验项：
     *   1. 胜者ID不为空
     *   2. 最终价格有效（最多2位小数，非负数）
     *   3. 胜者必须有处于 FROZEN 状态的报名记录
     *   4. 胜者的保证金必须有效且足够覆盖最终出价
     *
     * 安全目的：
     *   防止Redis数据被篡改或出现异常数据
     *   确保胜者是真实参与竞拍且已冻结保证金的用户
     *
     * @param snapshot Redis拍卖快照
     * @param frozen   处于冻结状态的报名列表
     * @return 胜者的报名记录
     * @throws BizException 校验失败时抛出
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
     * 将Redis快照应用到内存中的拍品实体
     *
     * 应用内容：
     *   - currentPrice：最终成交价
     *   - currentBidderId：最高出价者ID
     *   - bidCount：总出价次数
     *   - actualEndTime：实际结束时间
     *   - redisVersion：Redis版本号（乐观锁）
     *   - status：最终状态（ENDED/SOLD）
     *   - winnerId：胜者ID（仅 SOLD 时有值）
     *
     * 注意：
     *   此方法只修改内存对象，需配合数据库更新操作才能持久化
     *   数据库更新使用 finalizeOpenFromSnapshot 方法
     *
     * @param item     拍品实体（会被修改）
     * @param snapshot Redis快照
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
     * 判断拍卖状态是否为结算状态
     *
     * 结算状态说明：
     *   - ENDED：拍卖结束，无人出价或流拍
     *   - SOLD：拍卖成功售出，有胜者
     *
     * 结算状态的特征：
     *   - 拍卖时间已到期
     *   - 可以进行保证金结算操作
     *
     * @param status 拍卖状态码
     * @return 是否为结算状态
     */
    private boolean isSettlementStatus(Integer status) {
        return status != null && (status == AuctionStatus.ENDED.getCode()
                || status == AuctionStatus.SOLD.getCode());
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
     * 幂等处理：当检测到已是终态时，可安全地跳过重复操作
     *
     * @param status 拍卖状态码
     * @return 是否为终态
     */
    private boolean isTerminal(Integer status) {
        return status != null && (status == AuctionStatus.ENDED.getCode()
                || status == AuctionStatus.SOLD.getCode()
                || status == AuctionStatus.CANCELLED.getCode());
    }
}
