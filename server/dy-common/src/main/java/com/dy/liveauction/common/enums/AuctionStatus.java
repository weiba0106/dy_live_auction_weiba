package com.dy.liveauction.common.enums;

import lombok.Getter;

/**
 * 竞拍状态枚举
 *
 * 状态流转：
 *   PENDING(1) -> ACTIVE(2) -> ENDED(3)流拍 / SOLD(4)成交
 *   PENDING(1)/ACTIVE(2) -> CANCELLED(5)取消
 *
 * 注意：数据库中 auction_items.status 存的是 code（TINYINT），
 * Redis 裁决层 Lua 脚本中也以 code 字符串比较
 */
@Getter
public enum AuctionStatus {

    PENDING(1, "待开始"),
    ACTIVE(2, "竞拍中"),
    ENDED(3, "已结束(流拍)"),
    SOLD(4, "已成交"),
    CANCELLED(5, "已取消");

    private final int code;
    private final String desc;

    /**
     * 枚举构造
     *
     * @param code 数据库存储的状态码
     * @param desc 用户可见的状态描述
     */
    AuctionStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    /**
     * 从 code 获得枚举，用于数据库 TINYINT -> Java 枚举的映射
     */
    public static AuctionStatus fromCode(int code) {
        for (AuctionStatus s : values()) {
            if (s.code == code) return s;
        }
        return null;
    }

    /**
     * 是否允许出价
     */
    public boolean canBid() {
        return this == ACTIVE;
    }
}
