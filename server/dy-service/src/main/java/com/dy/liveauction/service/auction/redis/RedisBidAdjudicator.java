package com.dy.liveauction.service.auction.redis;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.dao.entity.AuctionItem;
import lombok.RequiredArgsConstructor;
import org.redisson.api.PendingResult;
import org.redisson.api.RMap;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RScript;
import org.redisson.api.RStream;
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

    private static final String BID_SCRIPT = """
            local stateKey = KEYS[1]
            local rankingKey = KEYS[2]
            local registrantsKey = KEYS[3]
            local streamKey = KEYS[4]
            local endZSetKey = KEYS[5]
            local requestKey = KEYS[6]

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

            redis.call('XADD', streamKey, '*',
                'event', 'BID_ACCEPTED',
                'requestId', requestId,
                'itemId', itemId,
                'roomId', roomId,
                'itemName', itemName,
                'userId', userId,
                'amountCents', tostring(amount),
                'oldPriceCents', tostring(currentPrice),
                'oldBidderId', oldBidder,
                'bidCount', tostring(bidCount),
                'actualEndTimeMs', tostring(newEndTime),
                'delayed', tostring(delayed),
                'sold', tostring(sold),
                'version', tostring(version))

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

    /**
     * 判断Redis Lua脚本模式是否启用
     *
     * 配置项：auction.bid.redis-lua-enabled
     * 默认为 true（启用Lua脚本保证原子性）
     * 可关闭降级到普通模式（不推荐，生产环境可能数据不一致）
     *
     * @return 是否启用Lua脚本模式
     */
    public boolean isEnabled() {
        return enabled;
    }

    /**
     * 检查拍品在Redis中是否有状态数据
     *
     * 用于判断拍卖是否已在Redis中初始化
     *
     * @param itemId 拍品ID
     * @return 是否存在状态数据
     */
    public boolean hasState(Long itemId) {
        return redissonClient.getMap(
                stateKey(itemId), StringCodec.INSTANCE).isExists();
    }

    /**
     * 获取出价消息流的积压情况
     *
     * 用于监控和排查：
     *   - pending：待处理的消息数量（已接收但未被消费）
     *   - deadLetter：死信消息数量（处理失败被丢弃）
     *
     * @param group 消费者组名称
     * @return 积压统计信息
     */
    public Backlog getBacklog(String group) {
        RStream<String, String> accepted =
                redissonClient.getStream(bidStreamKey(), StringCodec.INSTANCE);
        PendingResult pendingInfo = accepted.getPendingInfo(group);
        long pending = pendingInfo == null ? 0L : pendingInfo.getTotal();
        long deadLetters = redissonClient
                .getStream(deadLetterKey(), StringCodec.INSTANCE)
                .size();
        return new Backlog(pending, deadLetters);
    }

    /**
     * 初始化拍卖的Redis状态
     *
     * 初始化内容：
     *   - Hash结构存储拍卖核心状态（价格、出价者、时间等）
     *   - Set结构存储已报名用户列表
     *   - Sorted Set存储排行榜（按价格排序）
     *   - 若是ACTIVE状态则加入到期调度队列
     *
     * 初始化模式：
     *   - REPLACE_OPEN：替换已有数据（默认）
     *   - RECOVER_MISSING：仅当不存在时才初始化
     *
     * @param item 拍品实体
     * @param registrantIds 已报名用户ID列表
     * @return 是否初始化成功（已终态返回false）
     */
    public boolean initializeAuction(
            AuctionItem item, Collection<Long> registrantIds) {
        return initializeAuction(item, registrantIds, false);
    }

    /**
     * 仅在Redis状态缺失时初始化拍卖
     *
     * 适用场景：
     *   系统重启后恢复数据
     *   避免覆盖已存在的Redis状态
     *
     * @param item 拍品实体
     * @param registrantIds 已报名用户ID列表
     * @return 是否初始化成功（已有数据返回false）
     */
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

    /**
     * 添加用户到报名列表
     *
     * 报名后才能参与竞拍
     *
     * @param itemId 拍品ID
     * @param userId 用户ID
     */
    public void addRegistrant(Long itemId, Long userId) {
        redissonClient.getSet(registrantsKey(itemId), StringCodec.INSTANCE).add(String.valueOf(userId));
    }

    /**
     * 获取拍卖的当前快照
     *
     * 用于查询实时状态，不涉及锁或修改
     *
     * @param itemId 拍品ID
     * @return 拍卖快照（不存在返回null）
     */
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

    /**
     * 获取已到期的拍卖ID列表
     *
     * 扫描到期调度有序集合，返回所有endTime <= now的拍品ID
     * 用于定时任务触发结算
     *
     * @param now 当前时间
     * @return 已到期待结算的拍品ID列表
     */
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

    /**
     * 关闭已到期的拍卖
     *
     * 由定时任务调用，判断拍卖是否到期并关闭
     * 关闭逻辑：
     *   - 有胜者：状态改为SOLD(4)
     *   - 无胜者：状态改为ENDED(3)
     *
     * @param itemId 拍品ID
     * @param nowMs  当前时间戳（毫秒）
     * @return 关闭后的快照（未到期返回null）
     */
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

    /**
     * 取消开放的拍卖
     *
     * 将拍卖状态改为CANCELLED(5)
     * 适用于商家取消拍卖
     *
     * @param itemId 拍品ID
     * @return 取消后的快照（不开放返回null）
     */
    public RedisAuctionSnapshot cancelIfOpen(Long itemId) {
        List<Object> raw = redissonClient.getScript(StringCodec.INSTANCE).eval(
                RScript.Mode.READ_WRITE,
                CANCEL_SCRIPT,
                RScript.ReturnType.MULTI,
                Arrays.asList(stateKey(itemId), endZSetKey()),
                String.valueOf(itemId));
        return parseTerminalSnapshot(raw);
    }

    /**
     * 从到期调度队列中移除拍品
     *
     * 当拍卖提前结束（立即购买/取消）时调用
     *
     * @param itemId 拍品ID
     */
    public void removeEndSchedule(Long itemId) {
        redissonClient.getScoredSortedSet(endZSetKey(), StringCodec.INSTANCE)
                .remove(String.valueOf(itemId));
    }

    /**
     * 裁决出价请求（核心竞拍逻辑）
     *
     * 处理流程：
     *   1. 幂等检查（requestId防重复）
     *   2. 报名校验
     *   3. 状态校验（必须ACTIVE）
     *   4. 价格校验（最低加价、封顶价）
     *   5. 延时处理（快结束时出价延长）
     *   6. 更新状态（价格、胜者、版本）
     *   7. 发布事件到消息流
     *
     * 返回结果包含：
     *   - 出价是否被接受
     *   - 新的当前价格和胜者
     *   - 是否触发了延时
     *   - 是否立即成交（达到封顶价）
     *
     * @param itemId    拍品ID
     * @param userId    用户ID
     * @param amount    出价金额
     * @param now       当前时间
     * @param requestId 请求ID（用于幂等）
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
                        bidStreamKey(),
                        endZSetKey(),
                        requestKey(itemId)),
                String.valueOf(itemId),
                String.valueOf(userId),
                String.valueOf(amountCents),
                String.valueOf(toMillis(now)),
                requestId);
        return parseResult(itemId, userId, raw);
    }

    /**
     * 清除拍卖的所有Redis数据
     *
     * 清理内容：
     *   - stateKey：状态Hash
     *   - rankingKey：排行榜Sorted Set
     *   - registrantsKey：报名用户Set
     *   - requestKey：请求幂等Hash
     *   - endZSetKey：到期调度（单独移除）
     *
     * 适用场景：拍卖完全结束后清理Redis
     *
     * @param itemId 拍品ID
     */
    public void clearAuction(Long itemId) {
        redissonClient.getBucket(stateKey(itemId), StringCodec.INSTANCE).delete();
        redissonClient.getScoredSortedSet(rankingKey(itemId), StringCodec.INSTANCE).delete();
        redissonClient.getSet(registrantsKey(itemId), StringCodec.INSTANCE).delete();
        redissonClient.getBucket(requestKey(itemId), StringCodec.INSTANCE).delete();
        removeEndSchedule(itemId);
    }

    /**
     * 检查Redis中的版本号是否匹配
     *
     * 用于乐观锁校验：确保数据未被并发修改
     *
     * @param itemId  拍品ID
     * @param version 待校验的版本号
     * @return 版本是否匹配
     */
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

    private static String bidStreamKey() {
        return KEY_PREFIX + "bid:stream";
    }

    private static String deadLetterKey() {
        return KEY_PREFIX + "bid:dlq";
    }

    private static String endZSetKey() {
        return KEY_PREFIX + "end:zset";
    }

    public record Backlog(long pendingCount, long deadLetterCount) {
    }
}
