package com.dy.liveauction.service.auction.mq;

import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;

import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class BidFailureRouterTest {

    private final ConfirmedRabbitPublisher publisher = mock(ConfirmedRabbitPublisher.class);
    private final Channel channel = mock(Channel.class);

    @Test
    void firstTransientFailureIsConfirmedIntoTheOneSecondQueueBeforeSourceAck() throws Exception {
        Message source = sourceMessage(0);
        BidFailureRouter router = new BidFailureRouter(publisher);

        router.route(source, channel, new IllegalStateException("mysql unavailable"), false);

        var order = inOrder(publisher, channel);
        order.verify(publisher).publish(
                eq(BidRabbitTopology.RETRY_EXCHANGE),
                eq(BidRabbitTopology.RETRY_1S_ROUTING_KEY),
                eq("{\"eventId\":\"7:req-1\"}"),
                eq("7:req-1"),
                argThat(headers -> Integer.valueOf(1).equals(headers.get("x-retry-count"))));
        order.verify(channel).basicAck(42L, false);
    }

    @Test
    void fifthFailureIsConfirmedIntoTheDlqInsteadOfCyclingAgain() throws Exception {
        Message source = sourceMessage(4);
        BidFailureRouter router = new BidFailureRouter(publisher);

        router.route(source, channel, new IllegalStateException("still unavailable"), false);

        verify(publisher).publish(
                eq(BidRabbitTopology.DLX),
                eq(BidRabbitTopology.DEAD_ROUTING_KEY),
                eq("{\"eventId\":\"7:req-1\"}"),
                eq("7:req-1"),
                argThat(headers -> Integer.valueOf(4).equals(headers.get("x-retry-count"))
                        && "IllegalStateException".equals(headers.get("x-failure-type"))));
        verify(channel).basicAck(42L, false);
    }

    @Test
    void retryPublishFailureNacksAndRequeuesTheOriginalDelivery() throws Exception {
        Message source = sourceMessage(1);
        doThrow(new IllegalStateException("confirm timeout")).when(publisher).publish(
                eq(BidRabbitTopology.RETRY_EXCHANGE),
                eq(BidRabbitTopology.RETRY_5S_ROUTING_KEY),
                eq("{\"eventId\":\"7:req-1\"}"),
                eq("7:req-1"),
                org.mockito.ArgumentMatchers.anyMap());
        BidFailureRouter router = new BidFailureRouter(publisher);

        router.route(source, channel, new IllegalStateException("mysql unavailable"), false);

        verify(channel, never()).basicAck(42L, false);
        verify(channel).basicNack(42L, false, true);
    }

    @Test
    void malformedMessageSkipsRetryAndGoesStraightToTheDlq() throws Exception {
        Message source = sourceMessage(0);
        BidFailureRouter router = new BidFailureRouter(publisher);

        router.route(source, channel, new IllegalArgumentException("bad payload"), true);

        verify(publisher).publish(
                eq(BidRabbitTopology.DLX),
                eq(BidRabbitTopology.DEAD_ROUTING_KEY),
                eq("{\"eventId\":\"7:req-1\"}"),
                eq("7:req-1"),
                org.mockito.ArgumentMatchers.anyMap());
        verify(channel).basicAck(42L, false);
    }

    private Message sourceMessage(int retryCount) {
        MessageProperties properties = new MessageProperties();
        properties.setMessageId("7:req-1");
        properties.setDeliveryTag(42L);
        properties.setHeader("x-retry-count", retryCount);
        return new Message("{\"eventId\":\"7:req-1\"}"
                .getBytes(StandardCharsets.UTF_8), properties);
    }
}
