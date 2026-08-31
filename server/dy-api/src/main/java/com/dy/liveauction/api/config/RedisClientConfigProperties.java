package com.dy.liveauction.api.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Redis 连接配置属性 — 绑定 application.yml 中 redis.sdk.config.* 前缀
 *
 * 默认值适用于单机开发；生产需根据 Redis 部署形态与压测结果
 * 调整连接池大小、超时与重试参数
 */
@Data
@ConfigurationProperties(prefix = "redis.sdk.config", ignoreInvalidFields = true)
public class RedisClientConfigProperties {

    private String host;
    private int port;
    private String password;
    private int poolSize = 64;
    private int minIdleSize = 10;
    private int idleTimeout = 10000;
    private int connectTimeout = 10000;
    private int retryAttempts = 3;
    private int retryInterval = 1000;
    private int pingInterval = 0;
    private boolean keepAlive = true;
}
