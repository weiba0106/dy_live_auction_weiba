package com.dy.liveauction.service.auction.stream;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.Bid;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.BidMapper;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * 出价落库服务 — RabbitMQ 事件转 MySQL 持久化的事务边界
 *
 * 幂等三层防线：
 *   1. requestId 预检（existsByItemAndRequestId）：重复事件直接返回
 *   2. 唯一键 uk_bids_item_request_id(item_id, request_id)：并发下兜底，
 *      DuplicateKeyException 视为幂等成功
 *   3. 版本号保护：updateSnapshotIfNewer 带 WHERE redis_version < 新值，
 *      乱序事件无法回退拍品快照
 *
 * 有效出价标记：仅当事件版本与 DB 当前版本一致且出价人是当前最高者/中标人时，
 * 才将其标为有效（invalidate 其余），保证 DB 中任意时刻只有一条最高出价有效
 */
@Service
public class BidPersistenceService {

    private final AuctionItemMapper auctionItemMapper;
    private final BidMapper bidMapper;

    /**
     * 构造落库服务
     *
     * @param auctionItemMapper 拍品 Mapper（快照更新）
     * @param bidMapper         出价 Mapper
     */
    public BidPersistenceService(
            AuctionItemMapper auctionItemMapper, BidMapper bidMapper) {
        this.auctionItemMapper = auctionItemMapper;
        this.bidMapper = bidMapper;
    }

    /**
     * 落库单条出价事件（事务内完成）
     *
     * 业务流程：
     *   1. 行锁加载拍品，不存在抛 404
     *   2. requestId 幂等预检，已存在直接返回
     *   3. 插入出价记录（唯一键冲突也视为幂等成功）
     *   4. 拍品未终态且事件版本更新 → CAS 更新拍品快照（版本递增条件）
     *   5. 事件版本与 DB 当前版本一致且出价人匹配 → 标记有效出价
     *
     * 关键设计：拍品已终态（成交/流拍/取消）时不再更新快照，
     * 出价人校验改用 winnerId，保证终态后补到的事件不会破坏成交数据
     *
     * @param event 出价事件
     */
    @Transactional
    public void persist(BidAcceptedEvent event) {
        AuctionItem item = auctionItemMapper.selectByIdForUpdate(event.itemId());
        if (item == null) {
            throw new BizException(ErrorCode.AUCTION_NOT_FOUND);
        }
        if (bidMapper.existsByItemAndRequestId(event.itemId(), event.requestId())) {
            return;
        }

        Bid bid = event.toBid();
        try {
            bidMapper.insert(bid);
        } catch (DuplicateKeyException duplicate) {
            return;
        }

        long persistedVersion = item.getRedisVersion() == null
                ? 0L : item.getRedisVersion();
        boolean open = item.getStatus() != null
                && (item.getStatus() == 1 || item.getStatus() == 2);
        if (open && event.version() > persistedVersion) {
            int updated = auctionItemMapper.updateSnapshotIfNewer(
                    event.itemId(),
                    event.version(),
                    event.amount(),
                    event.userId(),
                    event.bidCount(),
                    event.actualEndTime());
            if (updated == 1) {
                persistedVersion = event.version();
                item.setRedisVersion(event.version());
                item.setCurrentBidderId(event.userId());
            }
        }

        boolean matchingVersion = event.version() == persistedVersion;
        boolean matchingBidder = open
                ? Objects.equals(event.userId(), item.getCurrentBidderId())
                : Objects.equals(event.userId(), item.getWinnerId());
        if (matchingVersion && matchingBidder) {
            bidMapper.invalidateActiveBids(event.itemId());
            int marked = bidMapper.markValidByItemAndRequestId(
                    event.itemId(), event.requestId());
            if (marked != 1) {
                throw new IllegalStateException(
                        "Failed to mark accepted bid valid: " + event.requestId());
            }
        }
    }
}
