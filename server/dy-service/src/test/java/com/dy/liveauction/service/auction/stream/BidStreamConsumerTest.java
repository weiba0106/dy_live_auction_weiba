package com.dy.liveauction.service.auction.stream;

import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.redisson.api.AutoClaimResult;
import org.redisson.api.PendingEntry;
import org.redisson.api.RScript;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.StreamMessageId;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BidStreamConsumerTest {

    private static final String STREAM_KEY = "auction:{auction}:bid:stream";
    private static final String DLQ_KEY = "auction:{auction}:bid:dlq";
    private static final String GROUP = "auction-bid-persistence";
    private static final String CONSUMER_NAME = "test-consumer";

    private final RedissonClient redissonClient = mock(RedissonClient.class);
    private final BidPersistenceService persistenceService = mock(BidPersistenceService.class);
    private final AuctionSettlementService settlementService =
            mock(AuctionSettlementService.class);
    private final RStream<String, String> stream = mock(RStream.class);
    private final RScript script = mock(RScript.class);
    private BidStreamConsumer consumer;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        doReturn(stream).when(redissonClient).getStream(STREAM_KEY, StringCodec.INSTANCE);
        doReturn(script).when(redissonClient).getScript(StringCodec.INSTANCE);
        consumer = new BidStreamConsumer(
                redissonClient, persistenceService, settlementService,
                GROUP, CONSUMER_NAME, 50, 30_000L, 5);
    }

    @Test
    void parserMapsTheExactTaskThreePayloadIncludingCentsMillisAndStreamTime() {
        StreamMessageId messageId = new StreamMessageId(epochMillis(19, 59, 58), 3);

        BidAcceptedEvent event = BidAcceptedEvent.parse(messageId, payload());

        assertThat(event.requestId()).isEqualTo("req-1");
        assertThat(event.itemId()).isEqualTo(7L);
        assertThat(event.roomId()).isEqualTo(5L);
        assertThat(event.itemName()).isEqualTo("Camera");
        assertThat(event.userId()).isEqualTo(9L);
        assertThat(event.amount()).isEqualByComparingTo(new BigDecimal("850.25"));
        assertThat(event.oldPrice()).isEqualByComparingTo(new BigDecimal("800.00"));
        assertThat(event.oldBidderId()).isEqualTo(8L);
        assertThat(event.bidCount()).isEqualTo(4);
        assertThat(event.actualEndTime()).isEqualTo(LocalDateTime.of(2026, 7, 26, 20, 0));
        assertThat(event.bidTime()).isEqualTo(LocalDateTime.of(2026, 7, 26, 19, 59, 58));
        assertThat(event.delayed()).isTrue();
        assertThat(event.sold()).isFalse();
        assertThat(event.version()).isEqualTo(3L);
    }

    @Test
    void malformedCentsOrMissingFieldsAreRejectedInsteadOfBeingAcknowledged() {
        Map<String, String> malformed = payload();
        malformed.put("amountCents", "850.25");
        malformed.remove("version");
        StreamMessageId messageId = messageId();

        consumer.process(messageId, malformed);

        verify(persistenceService, never()).persist(any());
        verify(stream, never()).ack(anyString(), any(StreamMessageId.class));
    }

    @Test
    void successfulPersistenceIsCompletedBeforeAcknowledgement() {
        StreamMessageId messageId = messageId();

        consumer.process(messageId, payload());

        InOrder order = inOrder(persistenceService, stream);
        order.verify(persistenceService).persist(any(BidAcceptedEvent.class));
        order.verify(stream).ack(GROUP, messageId);
    }

    @Test
    void failedPersistenceLeavesTheMessagePendingWithoutAcknowledgement() {
        doThrow(new RuntimeException("mysql unavailable"))
                .when(persistenceService).persist(any(BidAcceptedEvent.class));

        consumer.process(messageId(), payload());

        verify(stream, never()).ack(anyString(), any(StreamMessageId.class));
    }

    @Test
    void soldBidPersistsThenSettlesBeforeAcknowledgement() {
        Map<String, String> sold = payload();
        sold.put("sold", "1");
        StreamMessageId messageId = messageId();

        consumer.process(messageId, sold);

        InOrder order = inOrder(persistenceService, settlementService, stream);
        order.verify(persistenceService).persist(any(BidAcceptedEvent.class));
        order.verify(settlementService).settleDueAuction(
                eq(7L), eq(LocalDateTime.of(2026, 7, 26, 19, 59, 58)));
        order.verify(stream).ack(GROUP, messageId);
    }

    @Test
    void soldSettlementFailureLeavesThePersistedMessagePendingForIdempotentRetry() {
        Map<String, String> sold = payload();
        sold.put("sold", "1");
        doThrow(new IllegalStateException("settlement unavailable"))
                .when(settlementService).settleDueAuction(eq(7L), any(LocalDateTime.class));

        consumer.process(messageId(), sold);

        verify(persistenceService).persist(any(BidAcceptedEvent.class));
        verify(stream, never()).ack(anyString(), any(StreamMessageId.class));
    }

    @Test
    void ordinaryBidDoesNotInvokeAuctionSettlement() {
        consumer.process(messageId(), payload());

        verify(settlementService, never())
                .settleDueAuction(anyLong(), any(LocalDateTime.class));
    }

    @Test
    void groupInitializationIgnoresOnlyBusyGroup() {
        doThrow(new RedisException("BUSYGROUP Consumer Group name already exists"))
                .when(stream).createGroup(any(StreamCreateGroupArgs.class));

        assertThatCode(consumer::initializeGroup).doesNotThrowAnyException();
    }

    @Test
    void groupInitializationRethrowsOtherRedisFailures() {
        doThrow(new RedisException("NOAUTH Authentication required"))
                .when(stream).createGroup(any(StreamCreateGroupArgs.class));

        assertThatThrownBy(consumer::initializeGroup)
                .isInstanceOf(RedisException.class)
                .hasMessageContaining("NOAUTH");
    }

    @Test
    void fifthDeliveryGetsTheFifthAndFinalRealPersistenceAttempt() {
        StreamMessageId messageId = messageId();
        when(stream.autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50))
                .thenReturn(new AutoClaimResult<>(
                        StreamMessageId.MIN, Map.of(messageId, payload())));
        when(stream.listPending(GROUP, messageId, messageId, 1))
                .thenReturn(List.of(new PendingEntry(messageId, CONSUMER_NAME, 31_000L, 5L)));

        consumer.recoverPending();

        verify(persistenceService).persist(any(BidAcceptedEvent.class));
        verify(stream).ack(GROUP, messageId);
        verify(script, never()).eval(
                any(RScript.Mode.class), anyString(), any(RScript.ReturnType.class),
                any(List.class), any());
    }

    @Test
    void fifthFailedDeliveryAtomicallyDeadLettersTheRealFailureWithoutADirectAck() {
        StreamMessageId messageId = messageId();
        Map<String, String> original = payload();
        doThrow(new IllegalStateException("mysql unavailable"))
                .when(persistenceService).persist(any(BidAcceptedEvent.class));
        when(stream.autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50))
                .thenReturn(new AutoClaimResult<>(
                        StreamMessageId.MIN, Map.of(messageId, original)));
        when(stream.listPending(GROUP, messageId, messageId, 1))
                .thenReturn(List.of(new PendingEntry(messageId, CONSUMER_NAME, 31_000L, 5L)));

        consumer.recoverPending();

        verify(persistenceService).persist(any(BidAcceptedEvent.class));
        AtomicDlqCall dlqCall = atomicDlqCall();
        assertThat(dlqCall.keys()).containsExactly(STREAM_KEY, DLQ_KEY);
        assertThat(dlqCall.group()).isEqualTo(GROUP);
        assertThat(dlqCall.messageId()).isEqualTo(messageId.toString());
        assertThat(dlqCall.fields()).containsAllEntriesOf(original);
        assertThat(dlqCall.fields().get("originalStreamId")).isEqualTo(messageId.toString());
        assertThat(dlqCall.fields().get("failedAtMs")).matches("\\d+");
        assertThat(dlqCall.fields().get("reason")).isEqualTo("IllegalStateException");
        verify(stream, never()).ack(anyString(), any(StreamMessageId.class));
    }

    @Test
    void soldSettlementFailureAtTheDeliveryLimitAtomicallyMovesToDlqForRecovery() {
        StreamMessageId messageId = messageId();
        Map<String, String> sold = payload();
        sold.put("sold", "1");
        doThrow(new IllegalStateException("settlement unavailable"))
                .when(settlementService).settleDueAuction(
                        eq(7L), any(LocalDateTime.class));
        when(stream.autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50))
                .thenReturn(new AutoClaimResult<>(
                        StreamMessageId.MIN, Map.of(messageId, sold)));
        when(stream.listPending(GROUP, messageId, messageId, 1))
                .thenReturn(List.of(new PendingEntry(
                        messageId, CONSUMER_NAME, 31_000L, 5L)));

        consumer.recoverPending();

        verify(persistenceService).persist(any(BidAcceptedEvent.class));
        verify(settlementService).settleDueAuction(
                eq(7L), any(LocalDateTime.class));
        verify(stream, never()).ack(anyString(), any(StreamMessageId.class));
        AtomicDlqCall dlqCall = atomicDlqCall();
        assertThat(dlqCall.fields().get("sold")).isEqualTo("1");
        assertThat(dlqCall.fields().get("reason"))
                .isEqualTo("IllegalStateException");
    }

    @Test
    void malformedFifthDeliveryAtomicallyDeadLettersItsRealParsingFailure() {
        StreamMessageId messageId = messageId();
        Map<String, String> malformed = payload();
        malformed.remove("requestId");
        when(stream.autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50))
                .thenReturn(new AutoClaimResult<>(
                        StreamMessageId.MIN, Map.of(messageId, malformed)));
        when(stream.listPending(GROUP, messageId, messageId, 1))
                .thenReturn(List.of(new PendingEntry(messageId, CONSUMER_NAME, 31_000L, 5L)));

        consumer.recoverPending();

        verify(persistenceService, never()).persist(any());
        assertThat(atomicDlqCall().fields().get("reason"))
                .isEqualTo("IllegalArgumentException");
        verify(stream, never()).ack(anyString(), any(StreamMessageId.class));
    }

    @Test
    void atomicDeadLetterFailureLeavesTheSourceMessagePending() {
        StreamMessageId messageId = messageId();
        doThrow(new IllegalStateException("mysql unavailable"))
                .when(persistenceService).persist(any(BidAcceptedEvent.class));
        when(stream.autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50))
                .thenReturn(new AutoClaimResult<>(
                        StreamMessageId.MIN, Map.of(messageId, payload())));
        when(stream.listPending(GROUP, messageId, messageId, 1))
                .thenReturn(List.of(new PendingEntry(messageId, CONSUMER_NAME, 31_000L, 5L)));
        doThrow(new RedisException("script unavailable")).when(script).eval(
                eq(RScript.Mode.READ_WRITE),
                anyString(),
                eq(RScript.ReturnType.VALUE),
                any(List.class),
                any());

        assertThatThrownBy(consumer::recoverPending)
                .isInstanceOf(RedisException.class)
                .hasMessageContaining("script unavailable");

        verify(stream, never()).ack(anyString(), any(StreamMessageId.class));
    }

    @Test
    void pendingRecoveryAdvancesTheAutoClaimCursorAndResetsItAfterTheTail() {
        StreamMessageId next = new StreamMessageId(5000L, 0L);
        when(stream.autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50))
                .thenReturn(new AutoClaimResult<>(next, Map.of()))
                .thenReturn(new AutoClaimResult<>(StreamMessageId.MIN, Map.of()));
        when(stream.autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                next, 50))
                .thenReturn(new AutoClaimResult<>(StreamMessageId.MIN, Map.of()));

        consumer.recoverPending();
        consumer.recoverPending();
        consumer.recoverPending();

        InOrder order = inOrder(stream);
        order.verify(stream).autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50);
        order.verify(stream).autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                next, 50);
        order.verify(stream).autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50);
    }

    private StreamMessageId messageId() {
        return new StreamMessageId(epochMillis(19, 59, 58), 0);
    }

    private long epochMillis(int hour, int minute, int second) {
        return LocalDateTime.of(2026, 7, 26, hour, minute, second)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }

    private Map<String, String> payload() {
        Map<String, String> payload = new LinkedHashMap<>();
        payload.put("event", "BID_ACCEPTED");
        payload.put("requestId", "req-1");
        payload.put("itemId", "7");
        payload.put("roomId", "5");
        payload.put("itemName", "Camera");
        payload.put("userId", "9");
        payload.put("amountCents", "85025");
        payload.put("oldPriceCents", "80000");
        payload.put("oldBidderId", "8");
        payload.put("bidCount", "4");
        payload.put("actualEndTimeMs", String.valueOf(epochMillis(20, 0, 0)));
        payload.put("delayed", "1");
        payload.put("sold", "0");
        payload.put("version", "3");
        return payload;
    }

    private AtomicDlqCall atomicDlqCall() {
        var invocations = new ArrayList<>(mockingDetails(script).getInvocations());
        assertThat(invocations).hasSize(1);
        Object[] raw = invocations.get(0).getRawArguments();
        assertThat(raw[0]).isEqualTo(RScript.Mode.READ_WRITE);
        assertThat(raw[2]).isEqualTo(RScript.ReturnType.VALUE);
        @SuppressWarnings("unchecked")
        List<Object> keys = (List<Object>) raw[3];
        Object[] argv = (Object[]) raw[4];
        assertThat(argv.length).isGreaterThanOrEqualTo(4);
        Map<String, String> fields = new LinkedHashMap<>();
        for (int i = 2; i < argv.length; i += 2) {
            fields.put(String.valueOf(argv[i]), String.valueOf(argv[i + 1]));
        }
        return new AtomicDlqCall(
                keys, String.valueOf(argv[0]), String.valueOf(argv[1]), fields);
    }

    private record AtomicDlqCall(
            List<Object> keys,
            String group,
            String messageId,
            Map<String, String> fields) {
    }
}
