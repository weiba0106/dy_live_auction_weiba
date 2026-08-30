package com.dy.liveauction.service.auction.mq;

import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import com.dy.liveauction.service.auction.stream.BidAcceptedEvent;
import com.dy.liveauction.service.auction.stream.BidPersistenceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Manual-ACK RabbitMQ consumer for idempotent bid persistence and sold settlement. */
@Slf4j
@Component
@ConditionalOnProperty(name = "auction.bid.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class BidRabbitConsumer {

    private final BidPersistenceService persistenceService;
    private final AuctionSettlementService settlementService;
    private final BidFailureRouter failureRouter;
    private final ObjectMapper objectMapper;

    public BidRabbitConsumer(
            BidPersistenceService persistenceService,
            AuctionSettlementService settlementService,
            BidFailureRouter failureRouter,
            ObjectMapper objectMapper) {
        this.persistenceService = persistenceService;
        this.settlementService = settlementService;
        this.failureRouter = failureRouter;
        this.objectMapper = objectMapper;
    }

    @RabbitListener(queues = BidRabbitTopology.MAIN_QUEUE, ackMode = "MANUAL")
    public void onMessage(Message source, Channel channel) throws IOException {
        BidAcceptedMessage message;
        try {
            String json = new String(source.getBody(), StandardCharsets.UTF_8);
            message = BidAcceptedMessage.fromJson(objectMapper, json);
        } catch (IllegalArgumentException contractFailure) {
            log.warn("Invalid RabbitMQ bid contract: messageId={}, reason={}",
                    source.getMessageProperties().getMessageId(), contractFailure.getMessage());
            failureRouter.route(source, channel, contractFailure, true);
            return;
        }

        try {
            BidAcceptedEvent event = message.toPersistenceEvent();
            persistenceService.persist(event);
            if (event.sold()) {
                settlementService.settleDueAuction(event.itemId(), event.bidTime());
            }
            channel.basicAck(source.getMessageProperties().getDeliveryTag(), false);
        } catch (RuntimeException processingFailure) {
            log.warn("RabbitMQ bid processing failed: eventId={}, reason={}",
                    message.eventId(), processingFailure.toString());
            failureRouter.route(source, channel, processingFailure, false);
        }
    }
}
