package com.dy.liveauction.service.cache;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RBucket;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.function.Supplier;

/**
 * 通用 Redis 缓存服务 —— Cache-Aside 模式，Redis 异常不回抛
 *
 * 读：Redis miss（或不可用） → 查 DB → 返回
 * 写：Redis 不可用时只记日志，不影响主流程
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CacheService {

    private final RedissonClient redissonClient;

    /**
     * Cache-Aside 读取：命中直接返回；miss/Redis 异常回源 DB 并回填缓存
     *
     * @param key      缓存键
     * @param type     值类型（Redisson 序列化用）
     * @param ttl      回填 TTL
     * @param dbLoader DB 回源函数
     * @param <T>      值类型
     * @return 数据（DB 为 null 时不回填缓存）
     */
    @SuppressWarnings("unchecked")
    public <T> T getOrLoad(String key, Class<T> type, Duration ttl, Supplier<T> dbLoader) {
        try {
            RBucket<T> bucket = redissonClient.getBucket(key);
            T cached = bucket.get();
            if (cached != null) return cached;
        } catch (Exception e) {
            log.warn("Redis 读缓存失败 key={}, 回退DB", key, e);
        }

        T data = dbLoader.get();
        if (data != null) {
            try {
                redissonClient.getBucket(key).set(data, ttl);
            } catch (Exception e) {
                log.warn("Redis 写缓存失败 key={}", key, e);
            }
        }
        return data;
    }

    /**
     * 删除单个缓存键，失败仅记日志不影响主流程
     *
     * @param key 缓存键
     */
    public void invalidate(String key) {
        try {
            redissonClient.getBucket(key).delete();
        } catch (Exception e) {
            log.warn("Redis 清缓存失败 key={}", key, e);
        }
    }

    /**
     * 按前缀批量删除缓存（模式匹配），失败仅记日志
     *
     * @param prefix 键前缀
     */
    public void invalidatePrefix(String prefix) {
        try {
            redissonClient.getKeys().deleteByPattern(prefix + "*");
        } catch (Exception e) {
            log.warn("Redis 批量清缓存失败 prefix={}", prefix, e);
        }
    }
}
