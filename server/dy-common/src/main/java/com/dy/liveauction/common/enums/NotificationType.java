package com.dy.liveauction.common.enums;

import lombok.Getter;

/**
 * 站内通知类型枚举
 *
 * 对应 notifications.type 字段，通知由 NotificationService 写入、
 * 前端轮询或 WebSocket 推送后展示
 */
@Getter
public enum NotificationType {

    OUTBID(1, "被超越"),
    AUCTION_DELAY(2, "竞拍延时"),
    AUCTION_END(3, "竞拍结束"),
    AUCTION_WIN(4, "竞拍获胜"),
    ITEM_ON_SHELF(5, "商品上架提醒");

    private final int code;
    private final String desc;

    /**
     * 枚举构造
     *
     * @param code 数据库存储的类型码
     * @param desc 通知类型描述
     */
    NotificationType(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }
}
