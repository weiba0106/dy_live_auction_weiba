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

@Service
public class BidPersistenceService {

    private final AuctionItemMapper auctionItemMapper;
    private final BidMapper bidMapper;

    public BidPersistenceService(
            AuctionItemMapper auctionItemMapper, BidMapper bidMapper) {
        this.auctionItemMapper = auctionItemMapper;
        this.bidMapper = bidMapper;
    }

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
