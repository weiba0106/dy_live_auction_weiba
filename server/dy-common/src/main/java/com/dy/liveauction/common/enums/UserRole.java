package com.dy.liveauction.common.enums;

import lombok.Getter;

/**
 * 用户角色枚举
 *
 * MERCHANT(1) 主播/商家：可创建直播间、发布拍品、管理竞拍
 * USER(2) 普通用户：报名缴纳保证金、出价、支付订单
 * 对应 users.role 字段，JWT 中携带，接口层据此鉴权
 */
@Getter
public enum UserRole {

    MERCHANT(1, "主播/商家"),
    USER(2, "普通用户");

    private final int code;
    private final String desc;

    /**
     * 枚举构造
     *
     * @param code 数据库存储的角色码
     * @param desc 角色描述
     */
    UserRole(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }
}
