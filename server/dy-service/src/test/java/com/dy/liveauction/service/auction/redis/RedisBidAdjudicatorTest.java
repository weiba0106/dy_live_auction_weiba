package com.dy.liveauction.service.auction.redis;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.entity.AuctionItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.redisson.api.PendingResult;
import org.redisson.api.RMap;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RScript;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisBidAdjudicatorTest {

    private final RedissonClient redissonClient = mock(RedissonClient.class);
    private final RScript script = mock(RScript.class);
    private RedisBidAdjudicator adjudicator;

    @BeforeEach
    void setUp() {
        when(redissonClient.getScript(StringCodec.INSTANCE)).thenReturn(script);
        adjudicator = new RedisBidAdjudicator(redissonClient);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void initializationReturnsFalseWhenRedisPreservesAnExistingTerminalState() {
        doReturn("SKIPPED_TERMINAL")
                .when(script).eval(
                        eq(RScript.Mode.READ_WRITE),
                        anyString(),
                        eq(RScript.ReturnType.STATUS),
                        anyList(),
                        eq("7"), eq("5"), eq("Camera"), eq("2"),
                        eq("80000"), eq("80000"), eq(""), eq("0"),
                        eq("5000"), eq("-1"), anyString(), eq("10"),
                        eq("0"), eq("1"), eq("9"));

        assertThat(adjudicator.initializeAuction(activeItem(), List.of(9L)))
                .isFalse();
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void initializationReturnsTrueWhenRedisAcceptsTheSnapshot() {
        doReturn("OK")
                .when(script).eval(
                        eq(RScript.Mode.READ_WRITE),
                        anyString(),
                        eq(RScript.ReturnType.STATUS),
                        anyList(),
                        eq("7"), eq("5"), eq("Camera"), eq("2"),
                        eq("80000"), eq("80000"), eq(""), eq("0"),
                        eq("5000"), eq("-1"), anyString(), eq("10"),
                        eq("0"), eq("1"), eq("9"));

        assertThat(adjudicator.initializeAuction(activeItem(), List.of(9L)))
                .isTrue();
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void recoveryInitializationReturnsFalseWhenAnyStateAppearsDuringTheCheckRace() {
        doReturn("SKIPPED_EXISTING")
                .when(script).eval(
                        eq(RScript.Mode.READ_WRITE),
                        anyString(),
                        eq(RScript.ReturnType.STATUS),
                        anyList(),
                        eq("7"), eq("5"), eq("Camera"), eq("2"),
                        eq("80000"), eq("80000"), eq(""), eq("0"),
                        eq("5000"), eq("-1"), anyString(), eq("10"),
                        eq("0"), eq("1"), eq("9"), eq("RECOVER_MISSING"));

        assertThat(adjudicator.initializeAuctionIfMissing(
                activeItem(), List.of(9L))).isFalse();
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void recoveryLuaChecksRawKeyExistenceBeforeReadingOrMutatingState() {
        doReturn("SKIPPED_EXISTING")
                .when(script).eval(
                        eq(RScript.Mode.READ_WRITE),
                        anyString(),
                        eq(RScript.ReturnType.STATUS),
                        anyList(),
                        eq("7"), eq("5"), eq("Camera"), eq("2"),
                        eq("80000"), eq("80000"), eq(""), eq("0"),
                        eq("5000"), eq("-1"), anyString(), eq("10"),
                        eq("0"), eq("1"), eq("9"), eq("RECOVER_MISSING"));

        adjudicator.initializeAuctionIfMissing(activeItem(), List.of(9L));

        ArgumentCaptor<String> lua = ArgumentCaptor.forClass(String.class);
        verify(script).eval(
                eq(RScript.Mode.READ_WRITE),
                lua.capture(),
                eq(RScript.ReturnType.STATUS),
                anyList(),
                eq("7"), eq("5"), eq("Camera"), eq("2"),
                eq("80000"), eq("80000"), eq(""), eq("0"),
                eq("5000"), eq("-1"), anyString(), eq("10"),
                eq("0"), eq("1"), eq("9"), eq("RECOVER_MISSING"));
        assertThat(lua.getValue())
                .contains("redis.call('EXISTS', stateKey)");
        assertThat(lua.getValue().indexOf(
                "redis.call('EXISTS', stateKey)"))
                .isLessThan(lua.getValue().indexOf(
                        "redis.call('HGET', stateKey, 'status')"));
        assertThat(lua.getValue().indexOf(
                "redis.call('EXISTS', stateKey)"))
                .isLessThan(lua.getValue().indexOf(
                        "redis.call('DEL', stateKey"));
    }

    @Test
    void stateExistenceReadsTheTypedAuctionStateKey() {
        RMap<String, String> state = mock(RMap.class);
        doReturn(state).when(redissonClient).getMap(
                "auction:{auction}:7:state", StringCodec.INSTANCE);
        when(state.isExists()).thenReturn(true);

        assertThat(adjudicator.hasState(7L)).isTrue();
    }

    @Test
    void backlogReportsConsumerGroupPendingAndDeadLetterStreamLengths() {
        RStream<String, String> accepted = mock(RStream.class);
        RStream<String, String> deadLetters = mock(RStream.class);
        PendingResult pending = new PendingResult(
                3L, null, null, java.util.Map.of("consumer-1", 3L));
        doReturn(accepted).when(redissonClient).getStream(
                "auction:{auction}:bid:stream", StringCodec.INSTANCE);
        doReturn(deadLetters).when(redissonClient).getStream(
                "auction:{auction}:bid:dlq", StringCodec.INSTANCE);
        when(accepted.getPendingInfo("auction-bid-persistence"))
                .thenReturn(pending);
        when(deadLetters.size()).thenReturn(2L);

        assertThat(adjudicator.getBacklog("auction-bid-persistence"))
                .isEqualTo(new RedisBidAdjudicator.Backlog(3L, 2L));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void acceptedBidUsesSixSameSlotKeysAndBusinessArguments() {
        LocalDateTime now = LocalDateTime.of(2026, 7, 26, 19, 30);
        long endTimeMs = now.plusMinutes(5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        doReturn(List.of("OK", "85000|80000||3|" + endTimeMs + "|0|0|4|5|Camera"))
                .when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.MULTI),
                        anyList(), eq("7"), eq("9"), eq("85000"),
                        eq(String.valueOf(now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())),
                        eq("req-1"));

        RedisBidAdjudicationResult result =
                adjudicator.adjudicate(7L, 9L, new BigDecimal("850.00"), now, "req-1");

        assertThat(result.getAmount()).isEqualByComparingTo("850.00");
        assertThat(result.getOldPrice()).isEqualByComparingTo("800.00");
        assertThat(result.getBidCount()).isEqualTo(3);
        assertThat(result.getVersion()).isEqualTo(4L);
        assertThat(result.isDuplicate()).isFalse();

        ArgumentCaptor<List> keysCaptor = ArgumentCaptor.forClass(List.class);
        verify(script).eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.MULTI),
                keysCaptor.capture(), eq("7"), eq("9"), eq("85000"),
                eq(String.valueOf(now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())),
                eq("req-1"));
        assertThat(keysCaptor.getValue()).containsExactly(
                "auction:{auction}:7:state",
                "auction:{auction}:7:ranking",
                "auction:{auction}:7:registrants",
                "auction:{auction}:bid:stream",
                "auction:{auction}:end:zset",
                "auction:{auction}:7:requests");
    }

    @Test
    void duplicateReturnsTheOriginallyAcceptedResultAndMarksItDuplicate() {
        LocalDateTime now = LocalDateTime.of(2026, 7, 26, 19, 30);
        long endTimeMs = now.plusMinutes(5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        doReturn(List.of("DUPLICATE", "85000|80000|8|3|" + endTimeMs + "|1|0|4|5|Camera"))
                .when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.MULTI),
                        anyList(), eq("7"), eq("9"), eq("99900"),
                        eq(String.valueOf(now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())),
                        eq("req-1"));

        RedisBidAdjudicationResult result =
                adjudicator.adjudicate(7L, 9L, new BigDecimal("999.00"), now, "req-1");

        assertThat(result.getAmount()).isEqualByComparingTo("850.00");
        assertThat(result.getOldPrice()).isEqualByComparingTo("800.00");
        assertThat(result.getOldBidderId()).isEqualTo(8L);
        assertThat(result.isDelayed()).isTrue();
        assertThat(result.isDuplicate()).isTrue();
    }

    @Test
    void duplicatePreservesItemNameContainingSerializationDelimiter() {
        LocalDateTime now = LocalDateTime.of(2026, 7, 26, 19, 30);
        long endTimeMs = now.plusMinutes(5).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        doReturn(List.of("DUPLICATE",
                "85000|80000|8|3|" + endTimeMs + "|0|0|4|5|Camera|Limited"))
                .when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.MULTI),
                        anyList(), eq("7"), eq("9"), eq("85000"),
                        eq(String.valueOf(now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())),
                        eq("req-1"));

        RedisBidAdjudicationResult result =
                adjudicator.adjudicate(7L, 9L, new BigDecimal("850.00"), now, "req-1");

        assertThat(result.getItemName()).isEqualTo("Camera|Limited");
    }

    @Test
    void unregisteredBidMapsToExplicitBusinessError() {
        doReturn(List.of("NOT_REGISTERED"))
                .when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(), eq(RScript.ReturnType.MULTI),
                        anyList(), eq("7"), eq("9"), eq("85000"), anyString(), eq("req-1"));

        assertThatThrownBy(() -> adjudicator.adjudicate(
                7L, 9L, new BigDecimal("850.00"), LocalDateTime.now(), "req-1"))
                .isInstanceOf(BizException.class)
                .hasMessage("未报名或报名已失效，无法出价");
    }

    @Test
    void dueAuctionLookupUsesSharedEndScheduleAndEpochMillis() {
        LocalDateTime now = LocalDateTime.of(2026, 7, 26, 20, 30);
        long nowMs = now.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        RScoredSortedSet<String> endSchedule = mock(RScoredSortedSet.class);
        doReturn(endSchedule).when(redissonClient).getScoredSortedSet(
                "auction:{auction}:end:zset", StringCodec.INSTANCE);
        when(endSchedule.valueRange(0D, true, (double) nowMs, true))
                .thenReturn(List.of("7"));

        List<Long> dueIds = adjudicator.getDueAuctionIds(now);

        assertThat(dueIds).containsExactly(7L);
        verify(redissonClient).getScoredSortedSet(
                "auction:{auction}:end:zset", StringCodec.INSTANCE);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void closeIfDueReturnsTheCompleteSoldSnapshotFromTheAtomicDecision() {
        LocalDateTime endTime = LocalDateTime.of(2026, 7, 26, 20, 30);
        long endTimeMs = endTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        doReturn(List.of("OK", "4", "9", "126000", "8",
                String.valueOf(endTimeMs), "12"))
                .when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                        eq(RScript.ReturnType.MULTI), anyList(),
                        eq("7"), eq(String.valueOf(endTimeMs + 1)));

        RedisAuctionSnapshot snapshot = adjudicator.closeIfDue(7L, endTimeMs + 1);

        assertThat(snapshot.status()).isEqualTo(4);
        assertThat(snapshot.currentBidderId()).isEqualTo(9L);
        assertThat(snapshot.currentPrice()).isEqualByComparingTo("1260.00");
        assertThat(snapshot.bidCount()).isEqualTo(8);
        assertThat(snapshot.actualEndTime()).isEqualTo(endTime);
        assertThat(snapshot.version()).isEqualTo(12L);
        ArgumentCaptor<List> keys = ArgumentCaptor.forClass(List.class);
        verify(script).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                eq(RScript.ReturnType.MULTI), keys.capture(),
                eq("7"), eq(String.valueOf(endTimeMs + 1)));
        assertThat(keys.getValue()).containsExactly(
                "auction:{auction}:7:state",
                "auction:{auction}:end:zset");
    }

    @Test
    void closeIfDueReturnsNullWhenRedisSaysTheAuctionIsNotDue() {
        doReturn(List.of("NOT_DUE"))
                .when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                        eq(RScript.ReturnType.MULTI), anyList(), eq("7"), eq("1000"));

        assertThat(adjudicator.closeIfDue(7L, 1000L)).isNull();
    }

    @Test
    void maxPriceAlreadySoldStillReturnsTheCompleteTerminalSnapshotForMysqlRetry() {
        LocalDateTime endTime = LocalDateTime.of(2026, 7, 26, 20, 30);
        long endTimeMs = endTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        doReturn(List.of("ALREADY_CLOSED", "4", "9", "126000", "8",
                String.valueOf(endTimeMs), "12"))
                .when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                        eq(RScript.ReturnType.MULTI), anyList(), eq("7"), eq("1000"));

        RedisAuctionSnapshot snapshot = adjudicator.closeIfDue(7L, 1000L);

        assertThat(snapshot.status()).isEqualTo(4);
        assertThat(snapshot.currentBidderId()).isEqualTo(9L);
        assertThat(snapshot.currentPrice()).isEqualByComparingTo("1260.00");
        assertThat(snapshot.version()).isEqualTo(12L);
    }

    @Test
    void atomicCancellationReturnsCancelledSnapshotAndRepeatedCancellationCanReuseIt() {
        LocalDateTime endTime = LocalDateTime.of(2026, 7, 26, 20, 30);
        long endTimeMs = endTime.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        doReturn(List.of("OK", "5", "9", "90000", "5",
                String.valueOf(endTimeMs), "6"))
                .when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                        eq(RScript.ReturnType.MULTI), anyList(), eq("7"));

        RedisAuctionSnapshot snapshot = adjudicator.cancelIfOpen(7L);

        assertThat(snapshot.status()).isEqualTo(5);
        assertThat(snapshot.currentBidderId()).isEqualTo(9L);
        assertThat(snapshot.currentPrice()).isEqualByComparingTo("900.00");
        assertThat(snapshot.actualEndTime()).isEqualTo(endTime);
    }

    private AuctionItem activeItem() {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setRoomId(5L);
        item.setName("Camera");
        item.setStatus(2);
        item.setStartPrice(new BigDecimal("800.00"));
        item.setCurrentPrice(new BigDecimal("800.00"));
        item.setIncrementAmount(new BigDecimal("50.00"));
        item.setActualEndTime(LocalDateTime.of(2026, 7, 26, 20, 30));
        item.setDelaySeconds(10);
        return item;
    }
}
