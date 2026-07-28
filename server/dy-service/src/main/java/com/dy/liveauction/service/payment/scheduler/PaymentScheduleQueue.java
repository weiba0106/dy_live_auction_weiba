package com.dy.liveauction.service.payment.scheduler;

import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

@Component
public class PaymentScheduleQueue {

    public static final String TIMEOUT_KEY = "order:pay:timeout:zset";
    public static final String CONFIRM_KEY = "order:pay:confirm:zset";

    private final RScoredSortedSet<String> deadlines;
    private final RScoredSortedSet<String> confirmations;

    public PaymentScheduleQueue(RedissonClient redissonClient) {
        this.deadlines = redissonClient.getScoredSortedSet(
                TIMEOUT_KEY, StringCodec.INSTANCE);
        this.confirmations = redissonClient.getScoredSortedSet(
                CONFIRM_KEY, StringCodec.INSTANCE);
    }

    public void scheduleDeadline(Long orderId, LocalDateTime deadline) {
        deadlines.add(score(deadline), orderId.toString());
    }

    public void scheduleConfirmation(Long orderId, LocalDateTime protectUntil) {
        confirmations.add(score(protectUntil), orderId.toString());
    }

    public List<Long> claimDueDeadlines(LocalDateTime now, int limit) {
        return claim(deadlines, now, limit);
    }

    public List<Long> claimDueConfirmations(LocalDateTime now, int limit) {
        return claim(confirmations, now, limit);
    }

    public void clear(Long orderId) {
        removeDeadline(orderId);
        removeConfirmation(orderId);
    }

    public void removeDeadline(Long orderId) {
        deadlines.remove(orderId.toString());
    }

    public void removeConfirmation(Long orderId) {
        confirmations.remove(orderId.toString());
    }

    private List<Long> claim(
            RScoredSortedSet<String> schedule, LocalDateTime now, int limit) {
        if (limit <= 0) {
            return List.of();
        }
        Collection<String> due = schedule.valueRange(
                Double.NEGATIVE_INFINITY, true, score(now), true, 0, limit);
        List<Long> claimed = new ArrayList<>(due.size());
        for (String value : due) {
            if (schedule.remove(value)) {
                claimed.add(Long.valueOf(value));
            }
        }
        return claimed;
    }

    private double score(LocalDateTime time) {
        return time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
