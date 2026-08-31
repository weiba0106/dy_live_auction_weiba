package com.dy.liveauction.service.auction.mq;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class RabbitComponentWiringTest {

    @Test
    void productionConstructorsCanBeAutowiredBySpring() {
        try (AnnotationConfigApplicationContext context =
                     new AnnotationConfigApplicationContext()) {
            TestPropertyValues.of(
                    "auction.bid.transport=rabbitmq",
                    "auction.bid.rabbit.confirm-timeout-ms=5000",
                    "auction.bid.rabbit.outbox.batch-size=50",
                    "auction.bid.rabbit.outbox.lease-ms=30000",
                    "auction.bid.rabbit.outbox.retry-delay-ms=5000")
                    .applyTo(context);
            context.registerBean(RabbitTemplate.class, () -> mock(RabbitTemplate.class));
            context.registerBean(RedisBidOutbox.class, () -> mock(RedisBidOutbox.class));
            context.register(ConfirmedRabbitPublisher.class, BidOutboxRelay.class);

            context.refresh();

            assertThat(context.getBean(ConfirmedRabbitPublisher.class)).isNotNull();
            assertThat(context.getBean(BidOutboxRelay.class)).isNotNull();
        }
    }
}
