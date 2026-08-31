package com.dy.liveauction.service.auction.mq;

import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Declarable;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.ArrayList;
import java.util.List;

/** Durable RabbitMQ topology for accepted bid persistence. */
@Configuration
@ConditionalOnProperty(name = "auction.bid.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class BidRabbitTopology {

    public static final String MAIN_EXCHANGE = "auction.bid.exchange";
    public static final String RETRY_EXCHANGE = "auction.bid.retry.exchange";
    public static final String DLX = "auction.bid.dlx";
    public static final String MAIN_QUEUE = "auction.bid.persistence.queue";
    public static final String RETRY_1S_QUEUE = "auction.bid.retry.1s.queue";
    public static final String RETRY_5S_QUEUE = "auction.bid.retry.5s.queue";
    public static final String RETRY_30S_QUEUE = "auction.bid.retry.30s.queue";
    public static final String RETRY_120S_QUEUE = "auction.bid.retry.120s.queue";
    public static final String DLQ = "auction.bid.dlq";
    public static final String ACCEPTED_ROUTING_KEY = "bid.accepted";
    public static final String RETRY_1S_ROUTING_KEY = "bid.retry.1s";
    public static final String RETRY_5S_ROUTING_KEY = "bid.retry.5s";
    public static final String RETRY_30S_ROUTING_KEY = "bid.retry.30s";
    public static final String RETRY_120S_ROUTING_KEY = "bid.retry.120s";
    public static final String DEAD_ROUTING_KEY = "bid.dead";

    @Bean
    public Declarables bidDeclarables() {
        DirectExchange mainExchange = new DirectExchange(MAIN_EXCHANGE, true, false);
        DirectExchange retryExchange = new DirectExchange(RETRY_EXCHANGE, true, false);
        DirectExchange deadLetterExchange = new DirectExchange(DLX, true, false);

        Queue mainQueue = QueueBuilder.durable(MAIN_QUEUE)
                .deadLetterExchange(DLX)
                .deadLetterRoutingKey(DEAD_ROUTING_KEY)
                .build();
        Queue retry1s = retryQueue(RETRY_1S_QUEUE, 1_000);
        Queue retry5s = retryQueue(RETRY_5S_QUEUE, 5_000);
        Queue retry30s = retryQueue(RETRY_30S_QUEUE, 30_000);
        Queue retry120s = retryQueue(RETRY_120S_QUEUE, 120_000);
        Queue deadLetterQueue = QueueBuilder.durable(DLQ).build();

        List<Declarable> declarations = new ArrayList<>();
        declarations.add(mainExchange);
        declarations.add(retryExchange);
        declarations.add(deadLetterExchange);
        declarations.add(mainQueue);
        declarations.add(retry1s);
        declarations.add(retry5s);
        declarations.add(retry30s);
        declarations.add(retry120s);
        declarations.add(deadLetterQueue);
        declarations.add(BindingBuilder.bind(mainQueue).to(mainExchange).with(ACCEPTED_ROUTING_KEY));
        declarations.add(BindingBuilder.bind(retry1s).to(retryExchange).with(RETRY_1S_ROUTING_KEY));
        declarations.add(BindingBuilder.bind(retry5s).to(retryExchange).with(RETRY_5S_ROUTING_KEY));
        declarations.add(BindingBuilder.bind(retry30s).to(retryExchange).with(RETRY_30S_ROUTING_KEY));
        declarations.add(BindingBuilder.bind(retry120s).to(retryExchange).with(RETRY_120S_ROUTING_KEY));
        declarations.add(BindingBuilder.bind(deadLetterQueue).to(deadLetterExchange).with(DEAD_ROUTING_KEY));
        return new Declarables(declarations);
    }

    private Queue retryQueue(String name, int delayMs) {
        return QueueBuilder.durable(name)
                .ttl(delayMs)
                .deadLetterExchange(MAIN_EXCHANGE)
                .deadLetterRoutingKey(ACCEPTED_ROUTING_KEY)
                .build();
    }
}
