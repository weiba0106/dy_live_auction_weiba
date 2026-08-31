package com.dy.liveauction.service.auth.dto;

import lombok.Data;

/**
 * 注册请求 DTO（nickname/role 可缺省，缺省昵称=用户名、角色=普通用户）
 */
@Data
public class RegisterRequest {
    private String username;
    private String password;
    private String nickname;
    private Integer role;  // 1=主播, 2=用户
}
