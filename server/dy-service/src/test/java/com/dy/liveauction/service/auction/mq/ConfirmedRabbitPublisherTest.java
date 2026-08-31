package com.dy.liveauction.service.auction.mq;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.util.concurrent.SettableListenableFuture;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ConfirmedRabbitPublisherTest {

    private final RabbitTemplate template = mock(RabbitTemplate.class);

    @Test
    void acknowledgedPublishUsesPersistentDeliveryMandatoryRoutingAndCorrelation() {
        CorrelationData correlation = confirmed(true, null);
        ConfirmedRabbitPublisher publisher = new ConfirmedRabbitPublisher(
                template, Duration.ofSeconds(1), id -> correlation);

        publisher.publish("exchange", "route", "{\"eventId\":\"7:req-1\"}",
                "7:req-1", Map.of("x-retry-count", 2));

        ArgumentCaptor<Message> message = ArgumentCaptor.forClass(Message.class);
        verify(template).send(eq("exchange"), eq("route"), message.capture(), eq(correlation));
        assertThat(message.getValue().getBody())
                .isEqualTo("{\"eventId\":\"7:req-1\"}".getBytes(StandardCharsets.UTF_8));
        assertThat(message.getValue().getMessageProperties().getDeliveryMode())
                .isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(message.getValue().getMessageProperties().getMessageId())
                .isEqualTo("7:req-1");
        assertThat(message.getValue().getMessageProperties().getHeaders())
                .containsEntry("x-retry-count", 2);
        verify(template).setMandatory(true);
    }

    @Test
    void brokerNackFailsThePublishSoTheSourceRecordCannotBeRemoved() {
        CorrelationData correlation = confirmed(false, "disk unavailable");
        ConfirmedRabbitPublisher publisher = new ConfirmedRabbitPublisher(
                template, Duration.ofSeconds(1), id -> correlation);

        assertThatThrownBy(() -> publisher.publish(
                "exchange", "route", "{}", "7:req-1", Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("NACK");
    }

    @Test
    void mandatoryReturnFailsEvenWhenTheBrokerAlsoSendsAConfirmAck() {
        CorrelationData correlation = confirmed(true, null);
        when(correlation.getReturned()).thenReturn(mock(ReturnedMessage.class));
        ConfirmedRabbitPublisher publisher = new ConfirmedRabbitPublisher(
                template, Duration.ofSeconds(1), id -> correlation);

        assertThatThrownBy(() -> publisher.publish(
                "exchange", "missing-route", "{}", "7:req-1", Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("returned");
    }

    @Test
    void confirmTimeoutFailsInsteadOfAssumingTheMessageWasStored() {
        CorrelationData correlation = mock(CorrelationData.class);
        when(correlation.getFuture()).thenReturn(new SettableListenableFuture<>());
        ConfirmedRabbitPublisher publisher = new ConfirmedRabbitPublisher(
                template, Duration.ofMillis(1), id -> correlation);

        assertThatThrownBy(() -> publisher.publish(
                "exchange", "route", "{}", "7:req-1", Map.of()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("confirm");
    }

    private CorrelationData confirmed(boolean ack, String reason) {
        CorrelationData correlation = mock(CorrelationData.class);
        SettableListenableFuture<CorrelationData.Confirm> future =
                new SettableListenableFuture<>();
        future.set(new CorrelationData.Confirm(ack, reason));
        when(correlation.getFuture()).thenReturn(future);
        return correlation;
    }
}
