package com.dy.liveauction.service.auction.mq;

import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** Lease-based access to the Redis outbox written atomically by bid adjudication Lua. */
@Component
@ConditionalOnProperty(name = "auction.bid.transport", havingValue = "rabbitmq", matchIfMissing = true)
public class RedisBidOutbox {

    private static final String OWNERS_KEY = "auction:{auction}:bid:outbox:owners";
    private static final String CLAIM_LUA = """
            local payloadsKey = KEYS[1]
            local pendingKey = KEYS[2]
            local leasesKey = KEYS[3]
            local ownersKey = KEYS[4]
            local nowMs = tonumber(ARGV[1])
            local leaseUntilMs = tonumber(ARGV[2])
            local limit = tonumber(ARGV[3])
            local token = ARGV[4]

            local expired = redis.call('ZRANGEBYSCORE', leasesKey, '-inf', nowMs, 'LIMIT', 0, limit)
            for _, eventId in ipairs(expired) do
                redis.call('ZREM', leasesKey, eventId)
                redis.call('HDEL', ownersKey, eventId)
                if redis.call('HEXISTS', payloadsKey, eventId) == 1 then
                    redis.call('ZADD', pendingKey, nowMs, eventId)
                end
            end

            local due = redis.call('ZRANGEBYSCORE', pendingKey, '-inf', nowMs, 'LIMIT', 0, limit)
            local result = {}
            for _, eventId in ipairs(due) do
                local payload = redis.call('HGET', payloadsKey, eventId)
                redis.call('ZREM', pendingKey, eventId)
                if payload then
                    redis.call('ZADD', leasesKey, leaseUntilMs, eventId)
                    redis.call('HSET', ownersKey, eventId, token)
                    table.insert(result, eventId)
                    table.insert(result, payload)
                end
            end
            return result
            """;
    private static final String CONFIRM_LUA = """
            if redis.call('HGET', KEYS[4], ARGV[1]) ~= ARGV[2] then
                return 0
            end
            redis.call('HDEL', KEYS[1], ARGV[1])
            redis.call('ZREM', KEYS[2], ARGV[1])
            redis.call('ZREM', KEYS[3], ARGV[1])
            redis.call('HDEL', KEYS[4], ARGV[1])
            return 1
            """;
    private static final String RELEASE_LUA = """
            if redis.call('HGET', KEYS[4], ARGV[1]) ~= ARGV[2] then
                return 0
            end
            redis.call('ZREM', KEYS[3], ARGV[1])
            redis.call('HDEL', KEYS[4], ARGV[1])
            if redis.call('HEXISTS', KEYS[1], ARGV[1]) == 1 then
                redis.call('ZADD', KEYS[2], ARGV[3], ARGV[1])
            end
            return 1
            """;

    private final RScript script;

    public RedisBidOutbox(RedissonClient redissonClient) {
        this.script = redissonClient.getScript(StringCodec.INSTANCE);
    }

    public List<OutboxEntry> claim(
            long nowMs, long leaseMs, int batchSize, String leaseToken) {
        if (nowMs <= 0 || leaseMs <= 0 || batchSize <= 0
                || leaseToken == null || leaseToken.isBlank()) {
            throw new IllegalArgumentException("Outbox claim settings are invalid");
        }
        @SuppressWarnings("unchecked")
        List<Object> raw = (List<Object>) script.eval(
                RScript.Mode.READ_WRITE,
                CLAIM_LUA,
                RScript.ReturnType.MULTI,
                keys(),
                String.valueOf(nowMs),
                String.valueOf(Math.addExact(nowMs, leaseMs)),
                String.valueOf(batchSize),
                leaseToken);
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        if (raw.size() % 2 != 0) {
            throw new IllegalStateException("Redis outbox claim returned an invalid tuple list");
        }
        List<OutboxEntry> entries = new ArrayList<>(raw.size() / 2);
        for (int index = 0; index < raw.size(); index += 2) {
            entries.add(new OutboxEntry(
                    String.valueOf(raw.get(index)),
                    String.valueOf(raw.get(index + 1)),
                    leaseToken));
        }
        return entries;
    }

    public boolean confirm(String eventId, String leaseToken) {
        Number result = script.eval(
                RScript.Mode.READ_WRITE,
                CONFIRM_LUA,
                RScript.ReturnType.INTEGER,
                keys(),
                eventId,
                leaseToken);
        return result != null && result.longValue() == 1L;
    }

    public boolean release(String eventId, String leaseToken, long nextAttemptMs) {
        Number result = script.eval(
                RScript.Mode.READ_WRITE,
                RELEASE_LUA,
                RScript.ReturnType.INTEGER,
                keys(),
                eventId,
                leaseToken,
                String.valueOf(nextAttemptMs));
        return result != null && result.longValue() == 1L;
    }

    private List<Object> keys() {
        return List.of(
                RedisBidAdjudicator.bidOutboxPayloadsKey(),
                RedisBidAdjudicator.bidOutboxPendingKey(),
                RedisBidAdjudicator.bidOutboxLeasesKey(),
                OWNERS_KEY);
    }

    public record OutboxEntry(String eventId, String payload, String leaseToken) {
    }
}
