package com.dy.liveauction.service.auth.dto;

import lombok.AllArgsConstructor;
import lombok.Data;

/**
 * 登录/注册响应 DTO — JWT 令牌 + 用户基本信息（前端存 localStorage）
 */
@Data
@AllArgsConstructor
public class LoginResponse {
    private String token;
    private Long userId;
    private String nickname;
    private Integer role;
}
