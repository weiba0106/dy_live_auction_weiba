package com.dy.liveauction.service.auction.redis;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionItem;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RMap;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class RedisBidAdjudicator {

    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final String KEY_PREFIX = "auction:{auction}:";

    private static final String INITIALIZE_SCRIPT = """
            local stateKey = KEYS[1]
            local registrantsKey = KEYS[2]
            local rankingKey = KEYS[3]
            local endZSetKey = KEYS[4]

            local registrantCount = tonumber(ARGV[14])
            local initializeMode = ARGV[15 + registrantCount] or 'REPLACE_OPEN'
            if initializeMode == 'RECOVER_MISSING'
                    and redis.call('EXISTS', stateKey) == 1 then
                return 'SKIPPED_EXISTING'
            end

            local existingStatus = redis.call('HGET', stateKey, 'status')
            if existingStatus == '3'
                    or existingStatus == '4'
                    or existingStatus == '5' then
                return 'SKIPPED_TERMINAL'
            end

            redis.call('DEL', stateKey, registrantsKey, rankingKey)
            redis.call('HSET', stateKey,
                'itemId', ARGV[1],
                'roomId', ARGV[2],
                'name', ARGV[3],
                'status', ARGV[4],
                'startPriceCents', ARGV[5],
                'currentPriceCents', ARGV[6],
                'currentBidderId', ARGV[7],
                'bidCount', ARGV[8],
                'incrementCents', ARGV[9],
                'maxPriceCents', ARGV[10],
                'actualEndTimeMs', ARGV[11],
                'delaySeconds', ARGV[12],
                'version', ARGV[13])

            for i = 1, registrantCount do
                redis.call('SADD', registrantsKey, ARGV[14 + i])
            end

            if ARGV[4] == '2' and tonumber(ARGV[11]) > 0 then
                redis.call('ZADD', endZSetKey, ARGV[11], ARGV[1])
            else
                redis.call('ZREM', endZSetKey, ARGV[1])
            end
            return 'OK'
            """;

    /**
     * 出价裁决脚本（原子执行）：
     *   1. requestId 去重 → DUPLICATE 直接返回首次结果（幂等）
     *   2. 报名白名单校验 → 状态校验（缺失/非 ACTIVE）
     *   3. 到期校验 / 重复出价校验 / 封顶价校验 / 加价幅度校验
     *   4. 剩余时间 ≤ delaySeconds 时顺延结束时间（防秒杀狙击）
     *   5. 版本号 HINCRBY 递增，更新价格/出价人/排行榜
     *   6. 达到封顶价直接成交（status=4）
     *   7. 写入 RabbitMQ Outbox + requestId 去重表（TTL≥1天）
     */
    private static final String BID_SCRIPT = """
            local stateKey = KEYS[1]
            local rankingKey = KEYS[2]
            local registrantsKey = KEYS[3]
            local outboxPayloadsKey = KEYS[4]
            local outboxPendingKey = KEYS[5]
            local endZSetKey = KEYS[6]
            local requestKey = KEYS[7]

            local itemId = ARGV[1]
            local userId = ARGV[2]
            local amount = tonumber(ARGV[3])
            local nowMs = tonumber(ARGV[4])
            local requestId = ARGV[5]

            local saved = redis.call('HGET', requestKey, requestId)
            if saved then
                return {'DUPLICATE', saved}
            end

            if redis.call('SISMEMBER', registrantsKey, userId) ~= 1 then
                return {'NOT_REGISTERED'}
            end

            local status = redis.call('HGET', stateKey, 'status')
            if not status then
                return {'MISSING'}
            end
            if status ~= '2' then
                return {'NOT_ACTIVE', status}
            end

            local currentPrice = tonumber(redis.call('HGET', stateKey, 'currentPriceCents') or '0')
            local increment = tonumber(redis.call('HGET', stateKey, 'incrementCents') or '0')
            local maxPrice = tonumber(redis.call('HGET', stateKey, 'maxPriceCents') or '-1')
            local endTime = tonumber(redis.call('HGET', stateKey, 'actualEndTimeMs') or '0')
            local delaySeconds = tonumber(redis.call('HGET', stateKey, 'delaySeconds') or '0')
            local oldBidder = redis.call('HGET', stateKey, 'currentBidderId') or ''
            local roomId = redis.call('HGET', stateKey, 'roomId') or ''
            local itemName = redis.call('HGET', stateKey, 'name') or ''

            if endTime > 0 and endTime <= nowMs then
                return {'ENDED'}
            end
            if oldBidder == userId then
                return {'CURRENT_WINNER'}
            end
            if maxPrice >= 0 and amount > maxPrice then
                return {'MAX_EXCEEDED', tostring(maxPrice)}
            end

            local minBid = currentPrice + increment
            if amount < minBid then
                return {'INCREMENT_INVALID', tostring(currentPrice), tostring(minBid)}
            end

            local newEndTime = endTime
            local delayed = 0
            if endTime > 0 then
                local remainMs = endTime - nowMs
                if remainMs > 0 and remainMs <= delaySeconds * 1000 then
                    newEndTime = endTime + delaySeconds * 1000
                    delayed = 1
                    redis.call('ZADD', endZSetKey, newEndTime, itemId)
                end
            end

            local version = redis.call('HINCRBY', stateKey, 'version', 1)
            local bidCount = redis.call('HINCRBY', stateKey, 'bidCount', 1)
            redis.call('HSET', stateKey,
                'currentPriceCents', amount,
                'currentBidderId', userId,
                'actualEndTimeMs', newEndTime)
            redis.call('ZADD', rankingKey, amount, userId)

            local sold = 0
            if maxPrice >= 0 and amount >= maxPrice then
                sold = 1
                redis.call('HSET', stateKey, 'status', '4')
                redis.call('ZREM', endZSetKey, itemId)
            end

            local eventId = itemId .. ':' .. requestId
            local oldBidderJson = cjson.null
            if oldBidder ~= '' then
                oldBidderJson = tonumber(oldBidder)
            end
            local payload = cjson.encode({
                schemaVersion = 1,
                event = 'BID_ACCEPTED',
                eventId = eventId,
                requestId = requestId,
                itemId = tonumber(itemId),
                roomId = tonumber(roomId),
                itemName = itemName,
                userId = tonumber(userId),
                amountCents = amount,
                oldPriceCents = currentPrice,
                oldBidderId = oldBidderJson,
                bidCount = bidCount,
                actualEndTimeMs = newEndTime,
                delayed = delayed == 1,
                sold = sold == 1,
                version = version,
                occurredAtMs = nowMs
            })
            redis.call('HSET', outboxPayloadsKey, eventId, payload)
            redis.call('ZADD', outboxPendingKey, nowMs, eventId)

            local serialized = table.concat({
                tostring(amount), tostring(currentPrice), oldBidder,
                tostring(bidCount), tostring(newEndTime), tostring(delayed),
                tostring(sold), tostring(version), roomId, itemName
            }, '|')
            redis.call('HSET', requestKey, requestId, serialized)
            local ttl = math.max(86400, math.ceil((newEndTime - nowMs) / 1000) + 86400)
            redis.call('EXPIRE', requestKey, ttl)
            return {'OK', serialized}
            """;

    private static final String CLOSE_SCRIPT = """
            local stateKey = KEYS[1]
            local endZSetKey = KEYS[2]
            local itemId = ARGV[1]
            local nowMs = tonumber(ARGV[2])

            local status = redis.call('HGET', stateKey, 'status')
            if not status then
                return {'MISSING'}
            end
            local function snapshot(code, finalStatus)
                local winner = redis.call('HGET', stateKey, 'currentBidderId') or ''
                local price = redis.call('HGET', stateKey, 'currentPriceCents') or '0'
                local count = redis.call('HGET', stateKey, 'bidCount') or '0'
                local endTime = redis.call('HGET', stateKey, 'actualEndTimeMs') or '0'
                local version = redis.call('HGET', stateKey, 'version') or '0'
                return {code, finalStatus, winner, price, count, endTime, version}
            end
            if status == '3' or status == '4' or status == '5' then
                redis.call('ZREM', endZSetKey, itemId)
                return snapshot('ALREADY_CLOSED', status)
            end
            local endTime = tonumber(
                redis.call('HGET', stateKey, 'actualEndTimeMs') or '0')
            if status ~= '2' or endTime <= 0 or endTime > nowMs then
                return {'NOT_DUE'}
            end
            local winner = redis.call('HGET', stateKey, 'currentBidderId') or ''
            local finalStatus = winner == '' and '3' or '4'
            redis.call('HSET', stateKey, 'status', finalStatus)
            redis.call('ZREM', endZSetKey, itemId)
            return snapshot('OK', finalStatus)
            """;

    private static final String CANCEL_SCRIPT = """
            local stateKey = KEYS[1]
            local endZSetKey = KEYS[2]
            local itemId = ARGV[1]

            local status = redis.call('HGET', stateKey, 'status')
            if not status then
                return {'MISSING'}
            end
            local function snapshot(code, finalStatus)
                local winner = redis.call('HGET', stateKey, 'currentBidderId') or ''
                local price = redis.call('HGET', stateKey, 'currentPriceCents') or '0'
                local count = redis.call('HGET', stateKey, 'bidCount') or '0'
                local endTime = redis.call('HGET', stateKey, 'actualEndTimeMs') or '0'
                local version = redis.call('HGET', stateKey, 'version') or '0'
                return {code, finalStatus, winner, price, count, endTime, version}
            end
            if status == '3' or status == '4' or status == '5' then
                redis.call('ZREM', endZSetKey, itemId)
                return snapshot('ALREADY_CLOSED', status)
            end
            if status ~= '1' and status ~= '2' then
                return {'NOT_OPEN'}
            end
            redis.call('HSET', stateKey, 'status', '5')
            redis.call('ZREM', endZSetKey, itemId)
            return snapshot('OK', '5')
            """;

    private final RedissonClient redissonClient;

    @Value("${auction.bid.redis-lua-enabled:true}")
    private boolean enabled;

    public boolean isEnabled() {
        return enabled;
    }

    public boolean hasState(Long itemId) {
        return redissonClient.getMap(
                stateKey(itemId), StringCodec.INSTANCE).isExists();
    }

    /**
     * 统计 RabbitMQ 发布前的 Outbox 积压（待发布 + 已租约领取）
     *
     * @return 积压统计
     */
    public Backlog getBacklog() {
        long pending = redissonClient.getScoredSortedSet(
                bidOutboxPendingKey(), StringCodec.INSTANCE).size();
        long leased = redissonClient.getScoredSortedSet(
                bidOutboxLeasesKey(), StringCodec.INSTANCE).size();
        return new Backlog(pending + leased);
    }

    /**
     * 初始化拍品 Redis 状态（REPLACE_OPEN 模式，创建/开拍时调用）
     *
     * @param item          拍品实体（以其字段为状态源）
     * @param registrantIds 已报名用户 ID 集合（可为空）
     * @return true=初始化成功；false=Redis 已有终态或已存在被跳过
     */
    public boolean initializeAuction(
            AuctionItem item, Collection<Long> registrantIds) {
        return initializeAuction(item, registrantIds, false);
    }

    public boolean initializeAuctionIfMissing(
            AuctionItem item, Collection<Long> registrantIds) {
        return initializeAuction(item, registrantIds, true);
    }

    private boolean initializeAuction(
            AuctionItem item,
            Collection<Long> registrantIds,
            boolean recoverMissingOnly) {
        Collection<Long> safeRegistrantIds = registrantIds == null ? List.of() : registrantIds;
        List<Object> args = new ArrayList<>();
        args.add(String.valueOf(item.getId()));
        args.add(String.valueOf(item.getRoomId()));
        args.add(item.getName() == null ? "" : item.getName());
        args.add(String.valueOf(item.getStatus()));
        args.add(String.valueOf(toCents(item.getStartPrice())));
        args.add(String.valueOf(toCents(item.getCurrentPrice())));
        args.add(item.getCurrentBidderId() == null ? "" : String.valueOf(item.getCurrentBidderId()));
        args.add(String.valueOf(item.getBidCount() == null ? 0 : item.getBidCount()));
        args.add(String.valueOf(toCents(item.getIncrementAmount())));
        args.add(item.getMaxPrice() == null ? "-1" : String.valueOf(toCents(item.getMaxPrice())));
        args.add(String.valueOf(toMillis(item.getActualEndTime())));
        args.add(String.valueOf(item.getDelaySeconds() == null ? 0 : item.getDelaySeconds()));
        args.add(String.valueOf(item.getRedisVersion() == null ? 0L : item.getRedisVersion()));
        args.add(String.valueOf(safeRegistrantIds.size()));
        safeRegistrantIds.forEach(id -> args.add(String.valueOf(id)));
        if (recoverMissingOnly) {
            args.add("RECOVER_MISSING");
        }

        Object decision = redissonClient.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE,
                INITIALIZE_SCRIPT,
                RScript.ReturnType.STATUS,
                Arrays.asList(
                        stateKey(item.getId()),
                        registrantsKey(item.getId()),
                        rankingKey(item.getId()),
                        endZSetKey()),
                args.toArray());
        if ("OK".equals(String.valueOf(decision))) {
            return true;
        }
        if ("SKIPPED_TERMINAL".equals(String.valueOf(decision))) {
            return false;
        }
        if ("SKIPPED_EXISTING".equals(String.valueOf(decision))) {
            return false;
        }
        throw new BizException(500,
                "Unknown Redis initialization decision: " + decision);
    }

    public void addRegistrant(Long itemId, Long userId) {
        redissonClient.getSet(registrantsKey(itemId), StringCodec.INSTANCE).add(String.valueOf(userId));
    }

    public RedisAuctionSnapshot getSnapshot(Long itemId) {
        RMap<String, String> map = redissonClient.getMap(stateKey(itemId), StringCodec.INSTANCE);
        if (!map.isExists()) return null;
        Map<String, String> state = map.readAllMap();
        if (state == null || state.get("status") == null) return null;
        return new RedisAuctionSnapshot(
                fromCents(parseLong(state.get("currentPriceCents"), 0L)),
                nullableLong(state.get("currentBidderId")),
                (int) parseLong(state.get("bidCount"), 0L),
                fromMillis(parseLong(state.get("actualEndTimeMs"), 0L)),
                (int) parseLong(state.get("status"), 0L),
                parseLong(state.get("version"), 0L));
    }

    public List<Long> getDueAuctionIds(LocalDateTime now) {
        RScoredSortedSet<String> endSchedule = redissonClient.getScoredSortedSet(
                endZSetKey(), StringCodec.INSTANCE);
        Collection<String> dueIds = endSchedule
                .valueRange(0D, true, (double) toMillis(now), true);
        List<Long> result = new ArrayList<>(dueIds.size());
        for (String dueId : dueIds) {
            result.add(Long.valueOf(dueId));
        }
        return result;
    }

    public RedisAuctionSnapshot closeIfDue(Long itemId, long nowMs) {
        List<Object> raw = redissonClient.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE,
                CLOSE_SCRIPT,
                RScript.ReturnType.MULTI,
                Arrays.asList(stateKey(itemId), endZSetKey()),
                String.valueOf(itemId),
                String.valueOf(nowMs));
        return parseTerminalSnapshot(raw);
    }

    public RedisAuctionSnapshot cancelIfOpen(Long itemId) {
        List<Object> raw = redissonClient.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE,
                CANCEL_SCRIPT,
                RScript.ReturnType.MULTI,
                Arrays.asList(stateKey(itemId), endZSetKey()),
                String.valueOf(itemId));
        return parseTerminalSnapshot(raw);
    }

    public void removeEndSchedule(Long itemId) {
        redissonClient.getScoredSortedSet(endZSetKey(), StringCodec.INSTANCE)
                .remove(String.valueOf(itemId));
    }

    /**
     * 出价裁决入口：执行 BID_SCRIPT 原子裁决并解析结果
     *
     * 业务流程：
     *   1. 金额转分，组装 KEYS/ARGV
     *   2. EVAL 执行 Lua（幂等去重→报名→状态→规则→延时→成交判定→写 Outbox）
     *   3. 解析返回码：OK/DUPLICATE 构造结果，其余拒绝码抛对应业务异常
     *
     * @param itemId    拍品ID
     * @param userId    出价用户ID
     * @param amount    出价金额（元）
     * @param now       当前时间
     * @param requestId 幂等请求号
     * @return 裁决结果
     */
    public RedisBidAdjudicationResult adjudicate(
            Long itemId, Long userId, BigDecimal amount, LocalDateTime now, String requestId) {
        long amountCents = toCents(amount);
        List<Object> raw = redissonClient.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE,
                BID_SCRIPT,
                RScript.ReturnType.MULTI,
                Arrays.asList(
                        stateKey(itemId),
                        rankingKey(itemId),
                        registrantsKey(itemId),
                        bidOutboxPayloadsKey(),
                        bidOutboxPendingKey(),
                        endZSetKey(),
                        requestKey(itemId)),
                String.valueOf(itemId),
                String.valueOf(userId),
                String.valueOf(amountCents),
                String.valueOf(toMillis(now)),
                requestId);
        return parseResult(itemId, userId, raw);
    }

    public void clearAuction(Long itemId) {
        redissonClient.getBucket(stateKey(itemId), StringCodec.INSTANCE).delete();
        redissonClient.getScoredSortedSet(rankingKey(itemId), StringCodec.INSTANCE).delete();
        redissonClient.getSet(registrantsKey(itemId), StringCodec.INSTANCE).delete();
        redissonClient.getBucket(requestKey(itemId), StringCodec.INSTANCE).delete();
        removeEndSchedule(itemId);
    }

    public boolean isCurrentVersion(Long itemId, Long version) {
        Object current = redissonClient.getMap(stateKey(itemId), StringCodec.INSTANCE).get("version");
        return current != null && Long.parseLong(current.toString()) == version;
    }

    private RedisBidAdjudicationResult parseResult(Long itemId, Long userId, List<Object> raw) {
        String code = value(raw, 0);
        switch (code) {
            case "OK":
            case "DUPLICATE":
                String serialized = value(raw, 1);
                String[] fields = serialized == null ? new String[0] : serialized.split("\\|", 10);
                if (fields.length != 10) {
                    throw new BizException(500, "Redis 出价裁决结果格式错误");
                }
                RedisBidAdjudicationResult result = new RedisBidAdjudicationResult();
                result.setItemId(itemId);
                result.setRoomId(nullableLong(fields[8]));
                result.setItemName(fields[9]);
                result.setUserId(userId);
                result.setAmount(fromCents(Long.parseLong(fields[0])));
                result.setOldPrice(fromCents(Long.parseLong(fields[1])));
                result.setOldBidderId(nullableLong(fields[2]));
                result.setBidCount(Integer.valueOf(fields[3]));
                result.setActualEndTime(fromMillis(Long.parseLong(fields[4])));
                result.setDelayed("1".equals(fields[5]));
                result.setSold("1".equals(fields[6]));
                result.setVersion(Long.valueOf(fields[7]));
                result.setDuplicate("DUPLICATE".equals(code));
                return result;
            case "NOT_REGISTERED":
                throw new BizException(403, "未报名或报名已失效，无法出价");
            case "MISSING":
                throw new BizException(409, "竞拍实时状态未初始化，请稍后重试");
            case "NOT_ACTIVE":
                throw new BizException(ErrorCode.AUCTION_NOT_STARTED);
            case "ENDED":
                throw new BizException(ErrorCode.AUCTION_ALREADY_ENDED);
            case "CURRENT_WINNER":
                throw new BizException(400, "您已是当前最高出价者，无需重复出价");
            case "MAX_EXCEEDED":
                throw new BizException(ErrorCode.BID_TOO_LOW.getCode(),
                        "出价超过封顶价 " + fromCents(Long.parseLong(value(raw, 1))));
            case "INCREMENT_INVALID":
                throw new BizException(ErrorCode.BID_INCREMENT_INVALID.getCode(),
                        ErrorCode.BID_INCREMENT_INVALID.getMessage()
                                + "（当前价: " + fromCents(Long.parseLong(value(raw, 1)))
                                + ", 最低出价: " + fromCents(Long.parseLong(value(raw, 2))) + "）");
            default:
                throw new BizException(500, "未知 Redis 出价裁决结果: " + code);
        }
    }

    private RedisAuctionSnapshot parseTerminalSnapshot(List<Object> raw) {
        String code = value(raw, 0);
        if ("NOT_DUE".equals(code)
                || "NOT_OPEN".equals(code)
                || "MISSING".equals(code)) {
            return null;
        }
        if (!"OK".equals(code) && !"ALREADY_CLOSED".equals(code)) {
            throw new BizException(500, "Unknown Redis terminal decision: " + code);
        }
        if (raw == null || raw.size() != 7) {
            throw new BizException(500, "Invalid Redis terminal snapshot");
        }
        return new RedisAuctionSnapshot(
                fromCents(Long.parseLong(value(raw, 3))),
                nullableLong(value(raw, 2)),
                Integer.valueOf(value(raw, 4)),
                fromMillis(Long.parseLong(value(raw, 5))),
                Integer.valueOf(value(raw, 1)),
                Long.valueOf(value(raw, 6)));
    }

    private String value(List<Object> raw, int index) {
        Object value = raw == null || raw.size() <= index ? null : raw.get(index);
        return value == null ? null : value.toString();
    }

    private long toCents(BigDecimal amount) {
        if (amount == null) return 0L;
        return amount.setScale(2, RoundingMode.HALF_UP).movePointRight(2).longValueExact();
    }

    private BigDecimal fromCents(long cents) {
        return BigDecimal.valueOf(cents, 2);
    }

    private long toMillis(LocalDateTime time) {
        if (time == null) return 0L;
        return time.atZone(ZONE).toInstant().toEpochMilli();
    }

    private LocalDateTime fromMillis(long millis) {
        if (millis <= 0) return null;
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZONE);
    }

    private long parseLong(String value, long fallback) {
        return value == null || value.isBlank() ? fallback : Long.parseLong(value);
    }

    private Long nullableLong(String value) {
        return value == null || value.isBlank() ? null : Long.valueOf(value);
    }

    public static String rankingKey(Long itemId) {
        return KEY_PREFIX + itemId + ":ranking";
    }

    private static String stateKey(Long itemId) {
        return KEY_PREFIX + itemId + ":state";
    }

    private static String registrantsKey(Long itemId) {
        return KEY_PREFIX + itemId + ":registrants";
    }

    private static String requestKey(Long itemId) {
        return KEY_PREFIX + itemId + ":requests";
    }

    /** RabbitMQ Outbox 消息体 Hash Key */
    public static String bidOutboxPayloadsKey() {
        return KEY_PREFIX + "bid:outbox:payloads";
    }

    /** RabbitMQ Outbox 待发布 ZSet Key */
    public static String bidOutboxPendingKey() {
        return KEY_PREFIX + "bid:outbox:pending";
    }

    /** RabbitMQ Outbox 发布租约 ZSet Key */
    public static String bidOutboxLeasesKey() {
        return KEY_PREFIX + "bid:outbox:leases";
    }

    private static String endZSetKey() {
        return KEY_PREFIX + "end:zset";
    }

    /**
     * RabbitMQ 发布前 Outbox 积压统计。
     */
    public record Backlog(long pendingCount) {
    }
}
