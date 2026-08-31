package com.dy.liveauction.service.auction.mq;

import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Publishes a persistent message and returns only after correlated broker confirmation. */
@Component
@ConditionalOnProperty(name = "auction.bid.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class ConfirmedRabbitPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final Duration confirmTimeout;
    private final Function<String, CorrelationData> correlationFactory;

    @Autowired
    public ConfirmedRabbitPublisher(
            RabbitTemplate rabbitTemplate,
            @Value("${auction.bid.rabbit.confirm-timeout-ms:5000}") long confirmTimeoutMs) {
        this(rabbitTemplate, Duration.ofMillis(confirmTimeoutMs), CorrelationData::new);
    }

    ConfirmedRabbitPublisher(
            RabbitTemplate rabbitTemplate,
            Duration confirmTimeout,
            Function<String, CorrelationData> correlationFactory) {
        if (rabbitTemplate == null || confirmTimeout == null || confirmTimeout.isZero()
                || confirmTimeout.isNegative() || correlationFactory == null) {
            throw new IllegalArgumentException("Rabbit publisher settings are invalid");
        }
        this.rabbitTemplate = rabbitTemplate;
        this.confirmTimeout = confirmTimeout;
        this.correlationFactory = correlationFactory;
        this.rabbitTemplate.setMandatory(true);
    }

    public void publish(
            String exchange,
            String routingKey,
            String jsonPayload,
            String messageId,
            Map<String, Object> headers) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding(StandardCharsets.UTF_8.name());
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(messageId);
        properties.setCorrelationId(messageId);
        if (headers != null) {
            properties.getHeaders().putAll(headers);
        }
        Message message = new Message(jsonPayload.getBytes(StandardCharsets.UTF_8), properties);
        CorrelationData correlation = correlationFactory.apply(messageId);
        try {
            rabbitTemplate.send(exchange, routingKey, message, correlation);
            CorrelationData.Confirm confirm = correlation.getFuture().get(
                    confirmTimeout.toMillis(), TimeUnit.MILLISECONDS);
            if (confirm == null || !confirm.isAck()) {
                String reason = confirm == null ? "missing confirm" : confirm.getReason();
                throw new IllegalStateException("RabbitMQ Publisher Confirm NACK: " + reason);
            }
            if (correlation.getReturned() != null) {
                throw new IllegalStateException("RabbitMQ mandatory message was returned");
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for RabbitMQ confirm", exception);
        } catch (IllegalStateException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalStateException("RabbitMQ publisher confirm failed", exception);
        }
    }
}
