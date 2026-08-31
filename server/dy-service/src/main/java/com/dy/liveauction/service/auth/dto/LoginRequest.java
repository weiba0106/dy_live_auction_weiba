package com.dy.liveauction.service.auth.dto;

import lombok.Data;

/**
 * 登录请求 DTO（用户名 + 明文密码，仅传输用，服务端哈希后比对）
 */
@Data
public class LoginRequest {
    private String username;
    private String password;
}
