package com.dy.liveauction;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 直播竞拍系统启动类
 *
 * 说明：
 *   - @EnableScheduling 启用定时任务：竞拍结束调度（AuctionScheduler）、
 *     Redis 状态恢复对账（AuctionRedisRecovery）、支付超时处理（PaymentTimeoutScheduler）
 *   - 扫描 com.dy.liveauction 全包，聚合 dy-dao/dy-service/dy-api 三个模块
 */
@EnableScheduling
@SpringBootApplication
public class DyLiveAuctionApplication {

    /**
     * 应用入口
     *
     * @param args 命令行参数
     */
    public static void main(String[] args) {
        SpringApplication.run(DyLiveAuctionApplication.class, args);
    }
}
