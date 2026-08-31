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

/**
 * 支付调度延时队列 — 基于 Redis ZSet 的两条时间线
 *
 * 两条队列：
 *   - timeout：payDeadline 到期关单队列（score=截止时间毫秒）
 *   - confirm：protectUntil 保护期结束队列（支付中订单的最终判定）
 *
 * 领取语义：claim 时先删除再返回，ZREM 成功才算领到，
 * 多实例并发领取天然互斥；处理失败的任务由 DB 扫描调度器兜底
 */
@Component
public class PaymentScheduleQueue {

    /** 支付截止关单队列 Key */
    public static final String TIMEOUT_KEY = "order:pay:timeout:zset";
    /** 保护期结束判定队列 Key */
    public static final String CONFIRM_KEY = "order:pay:confirm:zset";

    private final RScoredSortedSet<String> deadlines;
    private final RScoredSortedSet<String> confirmations;

    /**
     * 构造两条延时队列
     *
     * @param redissonClient Redisson 客户端
     */
    public PaymentScheduleQueue(RedissonClient redissonClient) {
        this.deadlines = redissonClient.getScoredSortedSet(
                TIMEOUT_KEY, StringCodec.INSTANCE);
        this.confirmations = redissonClient.getScoredSortedSet(
                CONFIRM_KEY, StringCodec.INSTANCE);
    }

    /**
     * 投递支付截止关单任务
     *
     * @param orderId  订单ID
     * @param deadline 支付截止时间
     */
    public void scheduleDeadline(Long orderId, LocalDateTime deadline) {
        deadlines.add(score(deadline), orderId.toString());
    }

    /**
     * 投递保护期结束判定任务（支付中订单在 protectUntil 时最终判定）
     *
     * @param orderId      订单ID
     * @param protectUntil 保护期结束时间
     */
    public void scheduleConfirmation(Long orderId, LocalDateTime protectUntil) {
        confirmations.add(score(protectUntil), orderId.toString());
    }

    /**
     * 领取已到期的关单任务（领取即删除，多实例互斥）
     *
     * @param now   当前时间
     * @param limit 单轮领取上限
     * @return 到期的订单ID列表
     */
    public List<Long> claimDueDeadlines(LocalDateTime now, int limit) {
        return claim(deadlines, now, limit);
    }

    /**
     * 领取已到期的保护期判定任务
     *
     * @param now   当前时间
     * @param limit 单轮领取上限
     * @return 到期的订单ID列表
     */
    public List<Long> claimDueConfirmations(LocalDateTime now, int limit) {
        return claim(confirmations, now, limit);
    }

    /**
     * 清理订单在两条队列中的全部任务（订单终态后调用）
     *
     * @param orderId 订单ID
     */
    public void clear(Long orderId) {
        removeDeadline(orderId);
        removeConfirmation(orderId);
    }

    /**
     * 移除关单任务（支付成功后取消待关单）
     *
     * @param orderId 订单ID
     */
    public void removeDeadline(Long orderId) {
        deadlines.remove(orderId.toString());
    }

    /**
     * 移除保护期判定任务
     *
     * @param orderId 订单ID
     */
    public void removeConfirmation(Long orderId) {
        confirmations.remove(orderId.toString());
    }

    /**
     * 通用领取：取 score ≤ now 的前 limit 条，逐个 ZREM，成功才计入
     *
     * @param schedule 目标队列
     * @param now      当前时间
     * @param limit    领取上限
     * @return 领取到的订单ID
     */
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

    /** 时间转毫秒时间戳作为 ZSet score */
    private double score(LocalDateTime time) {
        return time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli();
    }
}
