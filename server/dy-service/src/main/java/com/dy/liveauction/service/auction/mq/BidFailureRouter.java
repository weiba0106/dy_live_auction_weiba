package com.dy.liveauction.service.auction.mq;

import com.rabbitmq.client.Channel;
import org.springframework.amqp.core.Message;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Reliably transfers failed source deliveries to retry queues or the terminal DLQ. */
@Component
@ConditionalOnProperty(name = "auction.bid.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class BidFailureRouter {

    private static final int MAX_DELIVERIES = 5;
    private static final String[] RETRY_ROUTES = {
            BidRabbitTopology.RETRY_1S_ROUTING_KEY,
            BidRabbitTopology.RETRY_5S_ROUTING_KEY,
            BidRabbitTopology.RETRY_30S_ROUTING_KEY,
            BidRabbitTopology.RETRY_120S_ROUTING_KEY
    };

    private final ConfirmedRabbitPublisher publisher;

    public BidFailureRouter(ConfirmedRabbitPublisher publisher) {
        this.publisher = publisher;
    }

    public void route(
            Message source,
            Channel channel,
            Throwable failure,
            boolean permanentFailure) throws IOException {
        long deliveryTag = source.getMessageProperties().getDeliveryTag();
        int retryCount = retryCount(source);
        boolean exhausted = retryCount >= MAX_DELIVERIES - 1;
        String exchange = permanentFailure || exhausted
                ? BidRabbitTopology.DLX : BidRabbitTopology.RETRY_EXCHANGE;
        String routingKey = permanentFailure || exhausted
                ? BidRabbitTopology.DEAD_ROUTING_KEY : RETRY_ROUTES[retryCount];
        String messageId = source.getMessageProperties().getMessageId();
        if (messageId == null || messageId.isBlank()) {
            messageId = "unidentified:" + UUID.randomUUID();
        }

        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("x-retry-count", permanentFailure || exhausted
                ? retryCount : retryCount + 1);
        headers.put("x-failure-type", failure.getClass().getSimpleName());
        headers.put("x-failure-message", truncate(failure.getMessage()));
        headers.put("x-failed-at-ms", System.currentTimeMillis());

        try {
            publisher.publish(
                    exchange,
                    routingKey,
                    new String(source.getBody(), StandardCharsets.UTF_8),
                    messageId,
                    headers);
            channel.basicAck(deliveryTag, false);
        } catch (RuntimeException publishFailure) {
            channel.basicNack(deliveryTag, false, true);
        }
    }

    private int retryCount(Message source) {
        Object raw = source.getMessageProperties().getHeaders().get("x-retry-count");
        if (raw == null) {
            return 0;
        }
        int value;
        if (raw instanceof Number number) {
            value = number.intValue();
        } else {
            try {
                value = Integer.parseInt(String.valueOf(raw));
            } catch (NumberFormatException exception) {
                return MAX_DELIVERIES - 1;
            }
        }
        return Math.max(0, Math.min(value, MAX_DELIVERIES - 1));
    }

    private String truncate(String message) {
        if (message == null) {
            return "";
        }
        return message.length() <= 512 ? message : message.substring(0, 512);
    }
}
