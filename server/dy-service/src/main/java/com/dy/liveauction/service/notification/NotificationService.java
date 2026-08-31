package com.dy.liveauction.service.notification;

import com.dy.liveauction.dao.entity.Notification;

/**
 * 站内通知服务接口 — 通知落库与业务场景封装
 * 通知类型：1=被超越 2=系统 3=结束/取消 4=中标
 */
public interface NotificationService {

    /**
     * 创建一条通知
     *
     * @param userId  接收用户ID
     * @param itemId  关联拍品ID
     * @param type    通知类型
     * @param content 通知文案
     */
    void create(Long userId, Long itemId, int type, String content);

    /**
     * 被超越通知：定向推给前任最高出价人
     *
     * @param outbidUserId 被超越用户ID
     * @param itemId       拍品ID
     * @param itemName     拍品名
     * @param newPrice     新最高价
     */
    void notifyOutbid(Long outbidUserId, Long itemId, String itemName, java.math.BigDecimal newPrice);

    /**
     * 竞拍结束通知：中标人收到中标通知，其余出价人收到结束通知
     *
     * @param itemId     拍品ID
     * @param itemName   拍品名
     * @param winnerId   中标人（流拍为 null）
     * @param finalPrice 成交价/最终价
     */
    void notifyAuctionEnd(Long itemId, String itemName, Long winnerId, java.math.BigDecimal finalPrice);

    /**
     * 竞拍取消通知：推给所有出价过的用户
     *
     * @param itemId   拍品ID
     * @param itemName 拍品名
     */
    void notifyAuctionCancelled(Long itemId, String itemName);
}
