package com.dy.liveauction.api.controller;

import com.dy.liveauction.common.result.Result;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康检查接口 —— 用于验证项目启动成功
 */
@RestController
public class HealthController {

    /**
     * 健康检查：验证应用存活与 HTTP 链路畅通，在白名单中无需认证
     *
     * @return 固定返回 "ok"
     */
    @GetMapping("/api/health")
    public Result<String> health() {
        return Result.ok("ok");
    }
}
