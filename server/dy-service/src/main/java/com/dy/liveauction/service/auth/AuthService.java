package com.dy.liveauction.service.auth;

import com.dy.liveauction.service.auth.dto.LoginRequest;
import com.dy.liveauction.service.auth.dto.LoginResponse;
import com.dy.liveauction.service.auth.dto.RegisterRequest;

/**
 * 认证服务接口 — 登录/注册，签发 JWT 令牌
 */
public interface AuthService {

    /**
     * 用户名密码登录，校验通过签发 JWT
     *
     * @param request 登录请求
     * @return 令牌与用户基本信息
     */
    LoginResponse login(LoginRequest request);

    /**
     * 注册新用户并直接签发 JWT（注册即登录）
     *
     * @param request 注册请求
     * @return 令牌与用户基本信息
     */
    LoginResponse register(RegisterRequest request);
}
