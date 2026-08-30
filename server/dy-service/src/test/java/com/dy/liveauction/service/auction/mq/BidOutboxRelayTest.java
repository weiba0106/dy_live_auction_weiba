package com.dy.liveauction.service.auction.mq;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BidOutboxRelayTest {

    private final RedisBidOutbox outbox = mock(RedisBidOutbox.class);
    private final ConfirmedRabbitPublisher publisher = mock(ConfirmedRabbitPublisher.class);

    @Test
    void confirmedRabbitPublishHappensBeforeTheOutboxRecordIsDeleted() {
        RedisBidOutbox.OutboxEntry entry = new RedisBidOutbox.OutboxEntry(
                "7:req-1", "{\"eventId\":\"7:req-1\"}", "lease-1");
        when(outbox.claim(1_000L, 30_000L, 10, "lease-1"))
                .thenReturn(List.of(entry));
        BidOutboxRelay relay = new BidOutboxRelay(
                outbox, publisher, 10, 30_000L, 5_000L,
                () -> 1_000L, () -> "lease-1");

        relay.poll();

        var order = inOrder(publisher, outbox);
        order.verify(publisher).publish(
                BidRabbitTopology.MAIN_EXCHANGE,
                BidRabbitTopology.ACCEPTED_ROUTING_KEY,
                entry.payload(), entry.eventId(), java.util.Map.of());
        order.verify(outbox).confirm(entry.eventId(), entry.leaseToken());
    }

    @Test
    void failedRabbitPublishReleasesTheRecordForADeferredRetry() {
        RedisBidOutbox.OutboxEntry entry = new RedisBidOutbox.OutboxEntry(
                "7:req-1", "{}", "lease-1");
        when(outbox.claim(1_000L, 30_000L, 10, "lease-1"))
                .thenReturn(List.of(entry));
        doThrow(new IllegalStateException("NACK")).when(publisher).publish(
                BidRabbitTopology.MAIN_EXCHANGE,
                BidRabbitTopology.ACCEPTED_ROUTING_KEY,
                entry.payload(), entry.eventId(), java.util.Map.of());
        BidOutboxRelay relay = new BidOutboxRelay(
                outbox, publisher, 10, 30_000L, 5_000L,
                () -> 1_000L, () -> "lease-1");

        relay.poll();

        verify(outbox, never()).confirm(entry.eventId(), entry.leaseToken());
        verify(outbox).release(entry.eventId(), entry.leaseToken(), 6_000L);
    }
}
