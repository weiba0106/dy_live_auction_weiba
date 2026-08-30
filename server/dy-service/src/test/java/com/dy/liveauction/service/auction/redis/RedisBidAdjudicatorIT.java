package com.dy.liveauction.service.auction.redis;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.service.auction.mq.BidAcceptedMessage;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.redisson.Redisson;
import org.redisson.api.RMap;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Opt-in execution of the production Lua scripts against a real, isolated
 * Redis logical database.
 *
 * <p>Required system properties when enabled:
 * {@code redis.it=true}, {@code redis.it.isolated=true}, and an explicit
 * {@code redis.it.database}. Host/port/password can be supplied through
 * {@code redis.it.host}, {@code redis.it.port}, and {@code redis.it.password}.
 * The explicit isolation acknowledgement prevents this test from deleting the
 * shared auction Outbox in a developer's normal Redis database.</p>
 */
@EnabledIfSystemProperty(named = "redis.it", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RedisBidAdjudicatorIT {

    private static final String KEY_PREFIX = "auction:{auction}:";
    private static final AtomicLong IDS =
            new AtomicLong(System.currentTimeMillis());

    private RedissonClient redisson;
    private RedisBidAdjudicator adjudicator;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private long itemId;

    @BeforeAll
    void connectToExplicitlyIsolatedRedis() {
        if (!Boolean.parseBoolean(
                System.getProperty("redis.it.isolated", "false"))) {
            throw new IllegalStateException(
                    "redis.it.isolated=true is required before Redis IT cleanup");
        }
        String databaseValue = System.getProperty("redis.it.database");
        if (databaseValue == null || databaseValue.isBlank()) {
            throw new IllegalStateException(
                    "redis.it.database must explicitly select an isolated logical DB");
        }

        String host = System.getProperty("redis.it.host", "127.0.0.1");
        int port = Integer.parseInt(System.getProperty("redis.it.port", "6379"));
        int database = Integer.parseInt(databaseValue);
        String password = System.getProperty("redis.it.password");

        Config config = new Config();
        var server = config.useSingleServer()
                .setAddress("redis://" + host + ":" + port)
                .setDatabase(database)
                .setConnectionMinimumIdleSize(1)
                .setConnectionPoolSize(16);
        if (password != null && !password.isBlank()) {
            server.setPassword(password);
        }
        redisson = Redisson.create(config);
        adjudicator = new RedisBidAdjudicator(redisson);
    }

    @BeforeEach
    void reserveItemAndCleanSharedTestKeys() {
        itemId = IDS.incrementAndGet();
        deleteTestKeys();
    }

    @AfterEach
    void cleanTestKeys() {
        deleteTestKeys();
    }

    @AfterAll
    void shutdownClient() {
        if (redisson != null) {
            redisson.shutdown();
        }
    }

    @Test
    void unregisteredBidIsRejectedByTheRealLuaScript() {
        adjudicator.initializeAuction(activeItem(List.of(9L).size()), List.of(9L));

        assertThatThrownBy(() -> adjudicator.adjudicate(
                itemId,
                10L,
                new BigDecimal("101.00"),
                LocalDateTime.now(),
                "unregistered-1"))
                .isInstanceOfSatisfying(BizException.class,
                        error -> assertThat(error.getCode()).isEqualTo(403));
        assertThat(outboxSize()).isZero();
    }

    @Test
    void registeredBidIsAcceptedAndAppendedToTheOutbox() {
        adjudicator.initializeAuction(activeItem(1), List.of(9L));

        RedisBidAdjudicationResult accepted = adjudicator.adjudicate(
                itemId,
                9L,
                new BigDecimal("101.00"),
                LocalDateTime.now(),
                "accepted-1");

        assertThat(accepted.getAmount()).isEqualByComparingTo("101.00");
        assertThat(accepted.getVersion()).isEqualTo(1L);
        assertThat(accepted.isDuplicate()).isFalse();
        assertThat(outboxSize()).isEqualTo(1L);
    }

    @Test
    void duplicateRequestIdReturnsOriginalDecisionAndOneOutboxEntry() {
        adjudicator.initializeAuction(activeItem(1), List.of(9L));

        RedisBidAdjudicationResult first = adjudicator.adjudicate(
                itemId,
                9L,
                new BigDecimal("101.00"),
                LocalDateTime.now(),
                "same-request");
        RedisBidAdjudicationResult duplicate = adjudicator.adjudicate(
                itemId,
                9L,
                new BigDecimal("150.00"),
                LocalDateTime.now(),
                "same-request");

        assertThat(first.getAmount()).isEqualByComparingTo("101.00");
        assertThat(duplicate.getAmount()).isEqualByComparingTo("101.00");
        assertThat(duplicate.getVersion()).isEqualTo(first.getVersion());
        assertThat(duplicate.isDuplicate()).isTrue();
        assertThat(outboxSize()).isEqualTo(1L);
    }

    @Test
    void fiftyConcurrentBidsPreserveMonotonicPriceAndVersion() throws Exception {
        List<Long> registrants = new ArrayList<>();
        for (long userId = 1; userId <= 50; userId++) {
            registrants.add(10_000L + userId);
        }
        adjudicator.initializeAuction(activeItem(registrants.size()), registrants);

        ExecutorService executor = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (Long userId : registrants) {
                futures.add(executor.submit(() -> {
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("concurrent bid start timed out");
                    }
                    for (int retry = 0; retry < 500; retry++) {
                        RedisAuctionSnapshot snapshot =
                                adjudicator.getSnapshot(itemId);
                        BigDecimal next =
                                snapshot.currentPrice().add(BigDecimal.ONE);
                        try {
                            adjudicator.adjudicate(
                                    itemId,
                                    userId,
                                    next,
                                    LocalDateTime.now(),
                                    "concurrent-" + userId);
                            return null;
                        } catch (BizException lostPriceRace) {
                            Thread.yield();
                        }
                    }
                    throw new AssertionError(
                            "bidder " + userId + " exhausted retries");
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(30, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
        }

        RedisAuctionSnapshot finalSnapshot = adjudicator.getSnapshot(itemId);
        assertThat(finalSnapshot.currentPrice()).isEqualByComparingTo("150.00");
        assertThat(finalSnapshot.bidCount()).isEqualTo(50);
        assertThat(finalSnapshot.version()).isEqualTo(50L);
        List<BidAcceptedMessage> entries = outboxEntries();
        assertThat(entries).hasSize(50);
        Set<String> requestIds = new HashSet<>();
        for (int index = 0; index < entries.size(); index++) {
            BidAcceptedMessage entry = entries.get(index);
            int expectedSequence = index + 1;
            assertThat(entry.event()).isEqualTo("BID_ACCEPTED");
            assertThat(entry.version()).isEqualTo(expectedSequence);
            assertThat(entry.amountCents()).isEqualTo(10_000L + expectedSequence * 100L);
            assertThat(requestIds.add(entry.requestId())).isTrue();
        }
        assertThat(requestIds).hasSize(50);
    }

    @Test
    void atomicCloseRejectsEveryLaterBid() {
        AuctionItem due = activeItem(1);
        due.setActualEndTime(LocalDateTime.now().minusSeconds(1));
        adjudicator.initializeAuction(due, List.of(9L));
        long nowMs = LocalDateTime.now()
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli();

        RedisAuctionSnapshot closed = adjudicator.closeIfDue(itemId, nowMs);

        assertThat(closed.status()).isEqualTo(3);
        assertThatThrownBy(() -> adjudicator.adjudicate(
                itemId,
                9L,
                new BigDecimal("101.00"),
                LocalDateTime.now(),
                "after-close"))
                .isInstanceOf(BizException.class);
        assertThat(outboxSize()).isZero();
    }

    private AuctionItem activeItem(int registrantCount) {
        AuctionItem item = new AuctionItem();
        item.setId(itemId);
        item.setRoomId(5L);
        item.setName("Redis IT item " + registrantCount);
        item.setStatus(2);
        item.setStartPrice(new BigDecimal("100.00"));
        item.setCurrentPrice(new BigDecimal("100.00"));
        item.setIncrementAmount(new BigDecimal("1.00"));
        item.setActualEndTime(LocalDateTime.now().plusMinutes(10));
        item.setDelaySeconds(0);
        item.setBidCount(0);
        item.setRedisVersion(0L);
        return item;
    }

    private long outboxSize() {
        return redisson.getMap(
                RedisBidAdjudicator.bidOutboxPayloadsKey(), StringCodec.INSTANCE).size();
    }

    private List<BidAcceptedMessage> outboxEntries() {
        RMap<String, String> payloads = redisson.getMap(
                RedisBidAdjudicator.bidOutboxPayloadsKey(), StringCodec.INSTANCE);
        List<BidAcceptedMessage> entries = payloads.values().stream()
                .map(payload -> BidAcceptedMessage.fromJson(objectMapper, payload))
                .sorted(Comparator.comparingLong(BidAcceptedMessage::version))
                .toList();
        return new ArrayList<>(entries);
    }

    private void deleteTestKeys() {
        if (redisson == null) {
            return;
        }
        redisson.getKeys().delete(
                KEY_PREFIX + itemId + ":state",
                KEY_PREFIX + itemId + ":ranking",
                KEY_PREFIX + itemId + ":registrants",
                KEY_PREFIX + itemId + ":requests",
                RedisBidAdjudicator.bidOutboxPayloadsKey(),
                RedisBidAdjudicator.bidOutboxPendingKey(),
                RedisBidAdjudicator.bidOutboxLeasesKey(),
                KEY_PREFIX + "bid:outbox:owners",
                KEY_PREFIX + "end:zset");
    }
}
