package com.dy.liveauction.service.auction.mq;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** Relays atomically recorded Redis outbox events to RabbitMQ with publisher confirms. */
@Slf4j
@Component
@ConditionalOnProperty(name = "auction.bid.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class BidOutboxRelay {

    private final RedisBidOutbox outbox;
    private final ConfirmedRabbitPublisher publisher;
    private final int batchSize;
    private final long leaseMs;
    private final long retryDelayMs;
    private final LongSupplier clock;
    private final Supplier<String> tokenFactory;

    @Autowired
    public BidOutboxRelay(
            RedisBidOutbox outbox,
            ConfirmedRabbitPublisher publisher,
            @Value("${auction.bid.rabbit.outbox.batch-size:50}") int batchSize,
            @Value("${auction.bid.rabbit.outbox.lease-ms:30000}") long leaseMs,
            @Value("${auction.bid.rabbit.outbox.retry-delay-ms:5000}") long retryDelayMs) {
        this(outbox, publisher, batchSize, leaseMs, retryDelayMs,
                System::currentTimeMillis, () -> UUID.randomUUID().toString());
    }

    BidOutboxRelay(
            RedisBidOutbox outbox,
            ConfirmedRabbitPublisher publisher,
            int batchSize,
            long leaseMs,
            long retryDelayMs,
            LongSupplier clock,
            Supplier<String> tokenFactory) {
        if (batchSize <= 0 || leaseMs <= 0 || retryDelayMs <= 0) {
            throw new IllegalArgumentException("Outbox relay settings must be positive");
        }
        this.outbox = outbox;
        this.publisher = publisher;
        this.batchSize = batchSize;
        this.leaseMs = leaseMs;
        this.retryDelayMs = retryDelayMs;
        this.clock = clock;
        this.tokenFactory = tokenFactory;
    }

    @Scheduled(fixedDelayString = "${auction.bid.rabbit.outbox.poll-interval-ms:100}")
    public void poll() {
        long nowMs = clock.getAsLong();
        String leaseToken = tokenFactory.get();
        try {
            for (RedisBidOutbox.OutboxEntry entry
                    : outbox.claim(nowMs, leaseMs, batchSize, leaseToken)) {
                publishOne(entry, nowMs);
            }
        } catch (RuntimeException exception) {
            log.error("Failed to poll Redis bid outbox", exception);
        }
    }

    private void publishOne(RedisBidOutbox.OutboxEntry entry, long claimedAtMs) {
        try {
            publisher.publish(
                    BidRabbitTopology.MAIN_EXCHANGE,
                    BidRabbitTopology.ACCEPTED_ROUTING_KEY,
                    entry.payload(),
                    entry.eventId(),
                    Map.of());
            if (!outbox.confirm(entry.eventId(), entry.leaseToken())) {
                log.warn("Bid outbox confirm lost its lease: eventId={}", entry.eventId());
            }
        } catch (RuntimeException exception) {
            boolean released = outbox.release(
                    entry.eventId(), entry.leaseToken(), claimedAtMs + retryDelayMs);
            log.warn("RabbitMQ bid publish failed: eventId={}, released={}, reason={}",
                    entry.eventId(), released, exception.toString());
        }
    }
}
