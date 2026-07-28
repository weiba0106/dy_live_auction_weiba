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

    public record RecoverySummary(
            int recoveredItems,
            int recoveredRegistrations,
            int failedItems,
            long pendingStream,
            long deadLetters) {
    }
}
