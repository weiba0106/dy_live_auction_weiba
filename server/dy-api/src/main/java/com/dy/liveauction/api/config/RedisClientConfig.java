package com.dy.liveauction.api.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.codec.JsonJacksonCodec;
import org.redisson.config.Config;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Redisson 客户端配置
 *
 * 设计要点：
 *   - 不使用 Spring Boot 自动装配，手动创建 RedissonClient，
 *     配置项从自定义前缀 redis.sdk.config.* 绑定（见 RedisClientConfigProperties）
 *   - 默认编解码用 JsonJacksonCodec；注意裁决层 Lua 相关 Key 均显式使用
 *     StringCodec，避免 JSON 序列化干扰 Lua 字符串比较
 */
@Configuration
@EnableConfigurationProperties(RedisClientConfigProperties.class)
public class RedisClientConfig {

    /**
     * 创建 Redisson 客户端单例
     *
     * 关键连接池参数（连接池大小/空闲超时/重试次数等）均由配置文件控制，
     * 生产环境需根据 Redis 部署形态调整（单机 -> 哨兵/集群）
     *
     * @param properties 绑定自 redis.sdk.config.* 的配置
     * @return RedissonClient 实例
     */
    @Bean("redissonClient")
    public RedissonClient redissonClient(RedisClientConfigProperties properties) {
        Config config = new Config();
        config.setCodec(JsonJacksonCodec.INSTANCE);

        config.useSingleServer()
                .setAddress("redis://" + properties.getHost() + ":" + properties.getPort())
                .setPassword(properties.getPassword())
                .setConnectionPoolSize(properties.getPoolSize())
                .setConnectionMinimumIdleSize(properties.getMinIdleSize())
                .setIdleConnectionTimeout(properties.getIdleTimeout())
                .setConnectTimeout(properties.getConnectTimeout())
                .setRetryAttempts(properties.getRetryAttempts())
                .setRetryInterval(properties.getRetryInterval())
                .setPingConnectionInterval(properties.getPingInterval())
                .setKeepAlive(properties.isKeepAlive());

        return Redisson.create(config);
    }
}
