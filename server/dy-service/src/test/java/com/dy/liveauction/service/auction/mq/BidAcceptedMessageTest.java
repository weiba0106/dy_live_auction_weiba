package com.dy.liveauction.service.auction.mq;

import com.dy.liveauction.service.auction.stream.BidAcceptedEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BidAcceptedMessageTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void validJsonUsesAdjudicationTimeAndConvertsCentsToThePersistenceEvent() {
        long endTimeMs = epochMillis(20, 0, 0);
        long occurredAtMs = epochMillis(19, 59, 58);
        String json = """
                {
                  "schemaVersion":1,
                  "event":"BID_ACCEPTED",
                  "eventId":"7:req-1",
                  "requestId":"req-1",
                  "itemId":7,
                  "roomId":5,
                  "itemName":"Camera",
                  "userId":9,
                  "amountCents":85025,
                  "oldPriceCents":80000,
                  "oldBidderId":8,
                  "bidCount":4,
                  "actualEndTimeMs":%d,
                  "delayed":true,
                  "sold":false,
                  "version":3,
                  "occurredAtMs":%d
                }
                """.formatted(endTimeMs, occurredAtMs);

        BidAcceptedMessage message = BidAcceptedMessage.fromJson(objectMapper, json);
        BidAcceptedEvent event = message.toPersistenceEvent();

        assertThat(message.eventId()).isEqualTo("7:req-1");
        assertThat(event.amount()).isEqualByComparingTo("850.25");
        assertThat(event.oldPrice()).isEqualByComparingTo("800.00");
        assertThat(event.actualEndTime()).isEqualTo(LocalDateTime.of(2026, 7, 26, 20, 0));
        assertThat(event.bidTime()).isEqualTo(LocalDateTime.of(2026, 7, 26, 19, 59, 58));
        assertThat(event.delayed()).isTrue();
        assertThat(event.sold()).isFalse();
    }

    @Test
    void mismatchedEventIdIsRejectedBeforeAnyDatabaseWork() {
        String json = validJson().replace("\"7:req-1\"", "\"8:req-1\"");

        assertThatThrownBy(() -> BidAcceptedMessage.fromJson(objectMapper, json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("eventId");
    }

    @Test
    void unknownSchemaIsRejectedInsteadOfBeingSilentlyMisread() {
        String json = validJson().replace("\"schemaVersion\":1", "\"schemaVersion\":2");

        assertThatThrownBy(() -> BidAcceptedMessage.fromJson(objectMapper, json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("schemaVersion");
    }

    @Test
    void extraFieldsAreRejectedToKeepTheWireContractExplicit() {
        String json = validJson().replace("\"occurredAtMs\":", "\"unexpected\":1,\"occurredAtMs\":");

        assertThatThrownBy(() -> BidAcceptedMessage.fromJson(objectMapper, json))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("payload");
    }

    private String validJson() {
        return """
                {"schemaVersion":1,"event":"BID_ACCEPTED","eventId":"7:req-1",
                "requestId":"req-1","itemId":7,"roomId":5,"itemName":"Camera",
                "userId":9,"amountCents":85025,"oldPriceCents":80000,"oldBidderId":null,
                "bidCount":4,"actualEndTimeMs":%d,"delayed":false,"sold":false,
                "version":3,"occurredAtMs":%d}
                """.formatted(epochMillis(20, 0, 0), epochMillis(19, 59, 58));
    }

    private long epochMillis(int hour, int minute, int second) {
        return LocalDateTime.of(2026, 7, 26, hour, minute, second)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli();
    }
}
