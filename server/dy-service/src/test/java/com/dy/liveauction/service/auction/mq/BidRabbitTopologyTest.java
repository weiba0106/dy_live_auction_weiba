package com.dy.liveauction.service.auction.mq;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.Declarables;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;

import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class BidRabbitTopologyTest {

    @Test
    void everyDeclaredExchangeAndQueueIsDurable() {
        Declarables declarables = new BidRabbitTopology().bidDeclarables();

        assertThat(declarables.getDeclarablesByType(DirectExchange.class))
                .hasSize(3)
                .allSatisfy(exchange -> assertThat(exchange.isDurable()).isTrue());
        assertThat(declarables.getDeclarablesByType(Queue.class))
                .hasSize(6)
                .allSatisfy(queue -> assertThat(queue.isDurable()).isTrue());
    }

    @Test
    void retryQueuesExpireIntoTheAcceptedBidRouteAtTheConfiguredDelays() {
        Declarables declarables = new BidRabbitTopology().bidDeclarables();
        Map<String, Queue> queues = declarables.getDeclarablesByType(Queue.class).stream()
                .collect(Collectors.toMap(Queue::getName, Function.identity()));

        assertRetryQueue(queues.get(BidRabbitTopology.RETRY_1S_QUEUE), 1_000);
        assertRetryQueue(queues.get(BidRabbitTopology.RETRY_5S_QUEUE), 5_000);
        assertRetryQueue(queues.get(BidRabbitTopology.RETRY_30S_QUEUE), 30_000);
        assertRetryQueue(queues.get(BidRabbitTopology.RETRY_120S_QUEUE), 120_000);
    }

    @Test
    void mainAndDeadLetterQueuesHaveTheirExplicitBindings() {
        Declarables declarables = new BidRabbitTopology().bidDeclarables();

        assertThat(declarables.getDeclarablesByType(Binding.class))
                .anySatisfy(binding -> {
                    assertThat(binding.getDestination()).isEqualTo(BidRabbitTopology.MAIN_QUEUE);
                    assertThat(binding.getExchange()).isEqualTo(BidRabbitTopology.MAIN_EXCHANGE);
                    assertThat(binding.getRoutingKey()).isEqualTo(BidRabbitTopology.ACCEPTED_ROUTING_KEY);
                })
                .anySatisfy(binding -> {
                    assertThat(binding.getDestination()).isEqualTo(BidRabbitTopology.DLQ);
                    assertThat(binding.getExchange()).isEqualTo(BidRabbitTopology.DLX);
                    assertThat(binding.getRoutingKey()).isEqualTo(BidRabbitTopology.DEAD_ROUTING_KEY);
                });
    }

    private void assertRetryQueue(Queue queue, int expectedDelayMs) {
        assertThat(queue).isNotNull();
        assertThat(queue.getArguments())
                .containsEntry("x-message-ttl", expectedDelayMs)
                .containsEntry("x-dead-letter-exchange", BidRabbitTopology.MAIN_EXCHANGE)
                .containsEntry("x-dead-letter-routing-key", BidRabbitTopology.ACCEPTED_ROUTING_KEY);
    }
}
