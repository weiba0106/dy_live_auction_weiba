package com.dy.liveauction.service.auction.stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.redisson.api.AutoClaimResult;
import org.redisson.api.PendingEntry;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.StreamMessageId;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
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
    private final RStream<String, String> stream = mock(RStream.class);
    private final RStream<String, String> dlq = mock(RStream.class);
    private BidStreamConsumer consumer;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        doReturn(stream).when(redissonClient).getStream(STREAM_KEY, StringCodec.INSTANCE);
        doReturn(dlq).when(redissonClient).getStream(DLQ_KEY, StringCodec.INSTANCE);
        consumer = new BidStreamConsumer(
                redissonClient, persistenceService, GROUP, CONSUMER_NAME, 50, 30_000L, 5);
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
        verify(dlq, never()).addAll(any());
    }

    @Test
    void recoveryAfterFiveFailedDeliveriesDeadLettersWithoutASixthPersistenceAttempt() {
        StreamMessageId messageId = messageId();
        Map<String, String> original = payload();
        when(stream.autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50))
                .thenReturn(new AutoClaimResult<>(
                        StreamMessageId.MIN, Map.of(messageId, original)));
        when(stream.listPending(GROUP, messageId, messageId, 1))
                .thenReturn(List.of(new PendingEntry(messageId, CONSUMER_NAME, 31_000L, 6L)));

        consumer.recoverPending();

        verify(persistenceService, never()).persist(any());
        ArgumentCaptor<Map<String, String>> deadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(dlq).addAll(deadCaptor.capture());
        Map<String, String> dead = deadCaptor.getValue();
        assertThat(dead).containsAllEntriesOf(original);
        assertThat(dead.get("originalStreamId")).isEqualTo(messageId.toString());
        assertThat(dead.get("failedAtMs")).matches("\\d+");
        assertThat(dead.get("reason")).isEqualTo("MaxDeliveriesExceededException");
        verify(stream).ack(GROUP, messageId);
    }

    @Test
    void malformedPendingPayloadCanEventuallyReachDlqWithoutBeingSilentlyLost() {
        StreamMessageId messageId = messageId();
        Map<String, String> malformed = payload();
        malformed.remove("requestId");
        when(stream.autoClaim(
                GROUP, CONSUMER_NAME, 30_000L, TimeUnit.MILLISECONDS,
                StreamMessageId.MIN, 50))
                .thenReturn(new AutoClaimResult<>(
                        StreamMessageId.MIN, Map.of(messageId, malformed)));
        when(stream.listPending(GROUP, messageId, messageId, 1))
                .thenReturn(List.of(new PendingEntry(messageId, CONSUMER_NAME, 31_000L, 6L)));

        consumer.recoverPending();

        verify(persistenceService, never()).persist(any());
        ArgumentCaptor<Map<String, String>> deadCaptor = ArgumentCaptor.forClass(Map.class);
        verify(dlq).addAll(deadCaptor.capture());
        assertThat(deadCaptor.getValue().get("reason")).isEqualTo("IllegalArgumentException");
        verify(stream).ack(GROUP, messageId);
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
}
