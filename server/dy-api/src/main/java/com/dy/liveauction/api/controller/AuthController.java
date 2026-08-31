package com.dy.liveauction.api.controller;

import com.dy.liveauction.common.result.Result;
import com.dy.liveauction.service.auth.AuthService;
import com.dy.liveauction.service.auth.dto.LoginRequest;
import com.dy.liveauction.service.auth.dto.LoginResponse;
import com.dy.liveauction.service.auth.dto.RegisterRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 认证控制器 — 登录/注册入口（在白名单中，无需 JWT）
 */
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;

    /**
     * 登录：校验用户名密码后签发 JWT（含 userId 与 role）
     *
     * @param request 登录请求（username + password）
     * @return 登录响应（token + 用户信息）
     */
    @PostMapping("/login")
    public Result<LoginResponse> login(@RequestBody LoginRequest request) {
        return Result.ok(authService.login(request));
    }

    /**
     * 注册：创建用户并直接返回登录态；密码存摘要不存明文；
     * role 区分主播（MERCHANT）与普通用户（USER）
     *
     * @param request 注册请求（username + password + role 等）
     * @return 登录响应（注册即登录）
     */
    @PostMapping("/register")
    public Result<LoginResponse> register(@RequestBody RegisterRequest request) {
        return Result.ok(authService.register(request));
    }
}
