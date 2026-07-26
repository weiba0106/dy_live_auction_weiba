package com.dy.liveauction.service.auction.stream;

import com.dy.liveauction.dao.entity.Bid;
import org.redisson.api.StreamMessageId;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Map;
import java.util.Set;

public record BidAcceptedEvent(
        String requestId,
        Long itemId,
        Long roomId,
        String itemName,
        Long userId,
        BigDecimal amount,
        BigDecimal oldPrice,
        Long oldBidderId,
        Integer bidCount,
        LocalDateTime actualEndTime,
        boolean delayed,
        boolean sold,
        Long version,
        LocalDateTime bidTime) {

    private static final Set<String> FIELDS = Set.of(
            "event", "requestId", "itemId", "roomId", "itemName", "userId",
            "amountCents", "oldPriceCents", "oldBidderId", "bidCount",
            "actualEndTimeMs", "delayed", "sold", "version");

    public static BidAcceptedEvent parse(
            StreamMessageId messageId, Map<String, String> payload) {
        if (messageId == null || payload == null || !payload.keySet().equals(FIELDS)) {
            throw new IllegalArgumentException("BID_ACCEPTED payload fields do not match the stream contract");
        }
        if (!"BID_ACCEPTED".equals(payload.get("event"))) {
            throw new IllegalArgumentException("Unsupported stream event");
        }

        String requestId = required(payload, "requestId");
        if (requestId.length() > 64) {
            throw new IllegalArgumentException("requestId is too long");
        }
        String itemName = required(payload, "itemName");
        long itemId = positiveLong(payload, "itemId");
        long roomId = positiveLong(payload, "roomId");
        long userId = positiveLong(payload, "userId");
        long amountCents = positiveLong(payload, "amountCents");
        long oldPriceCents = nonNegativeLong(payload, "oldPriceCents");
        Long oldBidderId = optionalPositiveLong(payload, "oldBidderId");
        int bidCount = positiveInt(payload, "bidCount");
        long actualEndTimeMs = positiveLong(payload, "actualEndTimeMs");
        long version = positiveLong(payload, "version");
        long acceptedAtMs = messageId.getId0();
        if (acceptedAtMs <= 0) {
            throw new IllegalArgumentException("Stream message timestamp must be positive");
        }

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
                binaryFlag(payload, "delayed"),
                binaryFlag(payload, "sold"),
                version,
                LocalDateTime.ofInstant(Instant.ofEpochMilli(acceptedAtMs), zone));
    }

    public Bid toBid() {
        Bid bid = new Bid();
        bid.setItemId(itemId);
        bid.setUserId(userId);
        bid.setBidAmount(amount);
        bid.setBidTime(bidTime);
        bid.setIsValid(0);
        bid.setRequestId(requestId);
        bid.setRedisVersion(version);
        return bid;
    }

    private static String required(Map<String, String> payload, String field) {
        String value = payload.get(field);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
        return value;
    }

    private static long positiveLong(Map<String, String> payload, String field) {
        long value = parseLong(payload, field);
        if (value <= 0) {
            throw new IllegalArgumentException(field + " must be positive");
        }
        return value;
    }

    private static long nonNegativeLong(Map<String, String> payload, String field) {
        long value = parseLong(payload, field);
        if (value < 0) {
            throw new IllegalArgumentException(field + " must not be negative");
        }
        return value;
    }

    private static Long optionalPositiveLong(Map<String, String> payload, String field) {
        String raw = payload.get(field);
        if (raw == null) {
            throw new IllegalArgumentException(field + " is required");
        }
        if (raw.isBlank()) {
            return null;
        }
        long value = parseLong(payload, field);
        if (value <= 0) {
            throw new IllegalArgumentException(field + " must be positive when present");
        }
        return value;
    }

    private static int positiveInt(Map<String, String> payload, String field) {
        long value = positiveLong(payload, field);
        if (value > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(field + " is too large");
        }
        return (int) value;
    }

    private static long parseLong(Map<String, String> payload, String field) {
        String raw = required(payload, field);
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(field + " must be an integer", exception);
        }
    }

    private static boolean binaryFlag(Map<String, String> payload, String field) {
        String value = required(payload, field);
        if ("1".equals(value)) {
            return true;
        }
        if ("0".equals(value)) {
            return false;
        }
        throw new IllegalArgumentException(field + " must be 0 or 1");
    }
}
