package com.dy.liveauction.service.auction.mq;

import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import com.dy.liveauction.service.auction.stream.BidAcceptedEvent;
import com.dy.liveauction.service.auction.stream.BidPersistenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class BidRabbitConsumerTest {

    private final BidPersistenceService persistence = mock(BidPersistenceService.class);
    private final AuctionSettlementService settlement = mock(AuctionSettlementService.class);
    private final BidFailureRouter failureRouter = mock(BidFailureRouter.class);
    private final Channel channel = mock(Channel.class);
    private final BidRabbitConsumer consumer = new BidRabbitConsumer(
            persistence, settlement, failureRouter, new ObjectMapper());

    @Test
    void ordinaryBidCommitsPersistenceBeforeManualAck() throws Exception {
        Message message = sourceMessage(false);

        consumer.onMessage(message, channel);

        var order = inOrder(persistence, channel);
        order.verify(persistence).persist(any(BidAcceptedEvent.class));
        order.verify(channel).basicAck(42L, false);
        verify(settlement, never()).settleDueAuction(any(), any());
    }

    @Test
    void soldBidPersistsAndSettlesBeforeManualAck() throws Exception {
        Message message = sourceMessage(true);

        consumer.onMessage(message, channel);

        ArgumentCaptor<BidAcceptedEvent> event = ArgumentCaptor.forClass(BidAcceptedEvent.class);
        var order = inOrder(persistence, settlement, channel);
        order.verify(persistence).persist(event.capture());
        order.verify(settlement).settleDueAuction(7L, event.getValue().bidTime());
        order.verify(channel).basicAck(42L, false);
    }

    @Test
    void databaseFailureIsRoutedAsTransientWithoutAcknowledgingInTheListener() throws Exception {
        Message message = sourceMessage(false);
        IllegalStateException failure = new IllegalStateException("mysql unavailable");
        doThrow(failure).when(persistence).persist(any(BidAcceptedEvent.class));

        consumer.onMessage(message, channel);

        verify(failureRouter).route(message, channel, failure, false);
        verify(channel, never()).basicAck(42L, false);
    }

    @Test
    void malformedContractIsRoutedDirectlyToDeadLetterHandling() throws Exception {
        MessageProperties properties = new MessageProperties();
        properties.setDeliveryTag(42L);
        Message message = new Message("{}".getBytes(StandardCharsets.UTF_8), properties);

        consumer.onMessage(message, channel);

        verify(failureRouter).route(
                eq(message), eq(channel), any(IllegalArgumentException.class), eq(true));
        verify(persistence, never()).persist(any());
        verify(channel, never()).basicAck(42L, false);
    }

    private Message sourceMessage(boolean sold) {
        long endTimeMs = LocalDateTime.of(2026, 7, 26, 20, 0)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        long occurredAtMs = LocalDateTime.of(2026, 7, 26, 19, 59, 58)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
        String json = """
                {"schemaVersion":1,"event":"BID_ACCEPTED","eventId":"7:req-1",
                "requestId":"req-1","itemId":7,"roomId":5,"itemName":"Camera",
                "userId":9,"amountCents":85025,"oldPriceCents":80000,"oldBidderId":8,
                "bidCount":4,"actualEndTimeMs":%d,"delayed":false,"sold":%s,
                "version":3,"occurredAtMs":%d}
                """.formatted(endTimeMs, sold, occurredAtMs);
        MessageProperties properties = new MessageProperties();
        properties.setMessageId("7:req-1");
        properties.setDeliveryTag(42L);
        return new Message(json.getBytes(StandardCharsets.UTF_8), properties);
    }
}
