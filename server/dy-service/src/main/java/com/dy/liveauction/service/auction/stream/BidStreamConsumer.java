package com.dy.liveauction.service.auction.stream;

import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.AutoClaimResult;
import org.redisson.api.PendingEntry;
import org.redisson.api.RScript;
import org.redisson.api.RStream;
import org.redisson.api.RedissonClient;
import org.redisson.api.StreamMessageId;
import org.redisson.api.stream.StreamCreateGroupArgs;
import org.redisson.api.stream.StreamReadGroupArgs;
import org.redisson.client.RedisException;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Slf4j
@Service
public class BidStreamConsumer {

    static final String STREAM_KEY = "auction:{auction}:bid:stream";
    static final String DLQ_KEY = "auction:{auction}:bid:dlq";
    private static final String DEAD_LETTER_LUA = """
            local deadId = redis.call('XADD', KEYS[2], '*', unpack(ARGV, 3))
            redis.call('XACK', KEYS[1], ARGV[1], ARGV[2])
            return deadId
            """;

    private final BidPersistenceService persistenceService;
    private final AuctionSettlementService settlementService;
    private final RStream<String, String> stream;
    private final RScript script;
    private final String group;
    private final String consumerName;
    private final int batchSize;
    private final long pendingIdleMs;
    private final int maxDeliveries;
    private StreamMessageId claimCursor = StreamMessageId.MIN;

    public BidStreamConsumer(
            RedissonClient redissonClient,
            BidPersistenceService persistenceService,
            AuctionSettlementService settlementService,
            @Value("${auction.bid.stream.group:auction-bid-persistence}") String group,
            @Value("${auction.bid.stream.consumer-name:${HOSTNAME:local}-${random.uuid}}")
            String consumerName,
            @Value("${auction.bid.stream.batch-size:50}") int batchSize,
            @Value("${auction.bid.stream.pending-idle-ms:30000}") long pendingIdleMs,
            @Value("${auction.bid.stream.max-deliveries:5}") int maxDeliveries) {
        if (batchSize <= 0 || pendingIdleMs <= 0 || maxDeliveries <= 0) {
            throw new IllegalArgumentException("Stream consumer limits must be positive");
        }
        this.persistenceService = persistenceService;
        this.settlementService = settlementService;
        this.stream = redissonClient.getStream(STREAM_KEY, StringCodec.INSTANCE);
        this.script = redissonClient.getScript(StringCodec.INSTANCE);
        this.group = group;
        this.consumerName = consumerName;
        this.batchSize = batchSize;
        this.pendingIdleMs = pendingIdleMs;
        this.maxDeliveries = maxDeliveries;
    }

    @EventListener(ContextRefreshedEvent.class)
    public void initializeGroup() {
        try {
            stream.createGroup(StreamCreateGroupArgs.name(group).makeStream());
        } catch (RedisException exception) {
            if (exception.getMessage() == null
                    || !exception.getMessage().contains("BUSYGROUP")) {
                throw exception;
            }
        }
    }

    @Scheduled(fixedDelayString = "${auction.bid.stream.poll-interval-ms:200}")
    public void poll() {
        try {
            Map<StreamMessageId, Map<String, String>> messages =
                    stream.readGroup(
                            group,
                            consumerName,
                            StreamReadGroupArgs.neverDelivered()
                                    .count(batchSize)
                                    .timeout(Duration.ofMillis(100)));
            messages.forEach(this::process);
            recoverPending();
        } catch (RuntimeException exception) {
            log.error("Failed to poll accepted bid stream", exception);
        }
    }

    boolean process(StreamMessageId messageId, Map<String, String> payload) {
        try {
            persist(messageId, payload);
            stream.ack(group, messageId);
            return true;
        } catch (RuntimeException exception) {
            log.warn("Accepted bid remains pending: streamId={}, reason={}",
                    messageId, exception.toString());
            return false;
        }
    }

    synchronized void recoverPending() {
        AutoClaimResult<String, String> claimed = stream.autoClaim(
                group,
                consumerName,
                pendingIdleMs,
                TimeUnit.MILLISECONDS,
                claimCursor,
                batchSize);
        if (claimed == null) {
            claimCursor = StreamMessageId.MIN;
            return;
        }
        StreamMessageId nextId = claimed.getNextId();
        claimCursor = nextId == null || StreamMessageId.MIN.equals(nextId)
                ? StreamMessageId.MIN : nextId;
        if (claimed.getMessages() == null) {
            return;
        }

        for (Map.Entry<StreamMessageId, Map<String, String>> message
                : claimed.getMessages().entrySet()) {
            StreamMessageId messageId = message.getKey();
            long deliveries = deliveryCount(messageId);
            if (deliveries < maxDeliveries) {
                process(messageId, message.getValue());
                continue;
            }
            if (deliveries > maxDeliveries) {
                deadLetterAtomically(
                        messageId,
                        message.getValue(),
                        "MaxDeliveriesExceededException");
                continue;
            }
            try {
                persist(messageId, message.getValue());
            } catch (RuntimeException failure) {
                deadLetterAtomically(
                        messageId,
                        message.getValue(),
                        failure.getClass().getSimpleName());
                continue;
            }
            stream.ack(group, messageId);
        }
    }

    private long deliveryCount(StreamMessageId messageId) {
        List<PendingEntry> entries =
                stream.listPending(group, messageId, messageId, 1);
        if (entries == null || entries.isEmpty()) {
            return 1L;
        }
        return entries.get(0).getLastTimeDelivered();
    }

    private void persist(
            StreamMessageId messageId, Map<String, String> payload) {
        BidAcceptedEvent event = BidAcceptedEvent.parse(messageId, payload);
        persistenceService.persist(event);
        if (event.sold()) {
            settlementService.settleDueAuction(event.itemId(), event.bidTime());
        }
    }

    private void deadLetterAtomically(
            StreamMessageId messageId,
            Map<String, String> payload,
            String reason) {
        Map<String, String> dead = new LinkedHashMap<>(payload);
        dead.put("originalStreamId", messageId.toString());
        dead.put("failedAtMs", String.valueOf(System.currentTimeMillis()));
        dead.put("reason", reason);

        List<Object> arguments = new ArrayList<>(2 + dead.size() * 2);
        arguments.add(group);
        arguments.add(messageId.toString());
        for (Map.Entry<String, String> field : dead.entrySet()) {
            arguments.add(field.getKey());
            arguments.add(field.getValue());
        }
        script.eval(
                RScript.Mode.READ_WRITE,
                DEAD_LETTER_LUA,
                RScript.ReturnType.VALUE,
                List.of(STREAM_KEY, DLQ_KEY),
                arguments.toArray());
    }
}
