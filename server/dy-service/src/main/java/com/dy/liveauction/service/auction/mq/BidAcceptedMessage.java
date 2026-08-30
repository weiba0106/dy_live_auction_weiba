package com.dy.liveauction.service.auction.mq;

import com.dy.liveauction.service.auction.stream.BidAcceptedEvent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

/** RabbitMQ wire contract for an accepted Redis-adjudicated bid. */
public record BidAcceptedMessage(
        Integer schemaVersion,
        String event,
        String eventId,
        String requestId,
        Long itemId,
        Long roomId,
        String itemName,
        Long userId,
        Long amountCents,
        Long oldPriceCents,
        Long oldBidderId,
        Integer bidCount,
        Long actualEndTimeMs,
        Boolean delayed,
        Boolean sold,
        Long version,
        Long occurredAtMs) {

    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final String EVENT_TYPE = "BID_ACCEPTED";

    public static BidAcceptedMessage fromJson(ObjectMapper objectMapper, String json) {
        if (objectMapper == null || json == null || json.isBlank()) {
            throw new IllegalArgumentException("RabbitMQ bid payload is required");
        }
        try {
            ObjectMapper strictMapper = objectMapper.copy()
                    .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
            BidAcceptedMessage message = strictMapper.readValue(json, BidAcceptedMessage.class);
            message.validate();
            return message;
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("RabbitMQ bid payload is invalid", exception);
        }
    }

    public BidAcceptedEvent toPersistenceEvent() {
        validate();
        ZoneId zone = ZoneId.systemDefault();
        return new BidAcceptedEvent(
                requestId,
                itemId,
                roomId,
                itemName,
                userId,
                BigDecimal.valueOf(amountCents, 2),
                BigDecimal.valueOf(oldPriceCents, 2),
                oldBidderId,
                bidCount,
                LocalDateTime.ofInstant(Instant.ofEpochMilli(actualEndTimeMs), zone),
                delayed,
                sold,
                version,
                LocalDateTime.ofInstant(Instant.ofEpochMilli(occurredAtMs), zone));
    }

    private void validate() {
        if (!Integer.valueOf(CURRENT_SCHEMA_VERSION).equals(schemaVersion)) {
            throw new IllegalArgumentException("Unsupported schemaVersion");
        }
        if (!EVENT_TYPE.equals(event)) {
            throw new IllegalArgumentException("Unsupported event type");
        }
        requireText(requestId, "requestId");
        if (requestId.length() > 64) {
            throw new IllegalArgumentException("requestId is too long");
        }
        requireText(itemName, "itemName");
        positive(itemId, "itemId");
        positive(roomId, "roomId");
        positive(userId, "userId");
        positive(amountCents, "amountCents");
        nonNegative(oldPriceCents, "oldPriceCents");
        if (oldBidderId != null && oldBidderId <= 0) {
            throw new IllegalArgumentException("oldBidderId must be positive when present");
        }
        if (bidCount == null || bidCount <= 0) {
            throw new IllegalArgumentException("bidCount must be positive");
        }
        positive(actualEndTimeMs, "actualEndTimeMs");
        positive(version, "version");
        positive(occurredAtMs, "occurredAtMs");
        if (delayed == null || sold == null) {
            throw new IllegalArgumentException("delayed and sold are required");
        }
        String expectedEventId = itemId + ":" + requestId;
        if (!expectedEventId.equals(eventId)) {
            throw new IllegalArgumentException("eventId does not match itemId and requestId");
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }

    private static void positive(Long value, String field) {
        if (value == null || value <= 0) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }

    private static void nonNegative(Long value, String field) {
        if (value == null || value < 0) {
            throw new IllegalArgumentException(field + " must not be negative");
        }
    }
}
