package com.dy.liveauction.common.enums;

import lombok.Getter;

/**
 * 直播间状态枚举
 *
 * 流转：OFFLINE(1) -> LIVE(2) -> ENDED(3)
 * 拍品创建时要求直播间处于 LIVE(2) 状态
 * 对应 live_rooms.status 字段
 */
@Getter
public enum LiveRoomStatus {

    OFFLINE(1, "未开播"),
    LIVE(2, "直播中"),
    ENDED(3, "已结束");

    private final int code;
    private final String desc;

    /**
     * 枚举构造
     *
     * @param code 数据库存储的状态码
     * @param desc 状态描述
     */
    LiveRoomStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    /**
     * 根据数据库 code 反查枚举，未匹配返回 null
     *
     * @param code 数据库中的状态码
     * @return 对应枚举或 null
     */
    public static LiveRoomStatus fromCode(int code) {
        for (LiveRoomStatus s : values()) {
            if (s.code == code) return s;
        }
        return null;
    }
}
