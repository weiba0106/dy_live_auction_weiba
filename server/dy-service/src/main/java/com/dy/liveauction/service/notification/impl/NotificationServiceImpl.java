package com.dy.liveauction.service.notification.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dy.liveauction.dao.entity.Bid;
import com.dy.liveauction.dao.entity.Notification;
import com.dy.liveauction.dao.entity.User;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.dao.mapper.NotificationMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.notification.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 站内通知服务实现 — 通知落库与各业务场景文案组装
 *
 * 受众计算：结束/取消场景从 bids 表取全部出价用户去重后逐个通知，
 * 成交场景中标人单独发中标通知（type=4），其余人发结束通知（type=3）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NotificationServiceImpl implements NotificationService {

    private final NotificationMapper notificationMapper;
    private final UserMapper userMapper;
    private final BidMapper bidMapper;

    /**
     * 创建一条通知（未读状态落库）
     *
     * @param userId  接收用户ID
     * @param itemId  关联拍品ID
     * @param type    通知类型
     * @param content 通知文案
     */
    @Override
    @Transactional
    public void create(Long userId, Long itemId, int type, String content) {
        Notification n = new Notification();
        n.setUserId(userId);
        n.setItemId(itemId);
        n.setType(type);
        n.setContent(content);
        n.setIsRead(0);
        notificationMapper.insert(n);
    }

    /**
     * 被超越通知（type=1）：附带新最高价
     *
     * @param outbidUserId 被超越用户ID
     * @param itemId       拍品ID
     * @param itemName     拍品名
     * @param newPrice     新最高价
     */
    @Override
    public void notifyOutbid(Long outbidUserId, Long itemId, String itemName, BigDecimal newPrice) {
        create(outbidUserId, itemId, 1,
                "您在『" + itemName + "』的出价被超越！当前最高价 ¥" + newPrice);
    }

    /**
     * 竞拍结束通知：中标人发中标通知（type=4），
     * 其余出价用户发结束通知（type=3），流拍时无中标人
     *
     * @param itemId     拍品ID
     * @param itemName   拍品名
     * @param winnerId   中标人（流拍为 null）
     * @param finalPrice 成交价
     */
    @Override
    public void notifyAuctionEnd(Long itemId, String itemName, Long winnerId, BigDecimal finalPrice) {
        if (winnerId != null) {
            User winner = userMapper.selectById(winnerId);
            create(winnerId, itemId, 4,
                    "恭喜！您以 ¥" + finalPrice + " 拍得『" + itemName + "』");
        }
        // 通知所有出价过的用户
        List<Bid> bids = bidMapper.selectList(
                new LambdaQueryWrapper<Bid>().eq(Bid::getItemId, itemId));
        Set<Long> userIds = bids.stream().map(Bid::getUserId).collect(Collectors.toSet());
        for (Long uid : userIds) {
            if (!uid.equals(winnerId)) {
                create(uid, itemId, 3, "竞拍『" + itemName + "』已结束，成交价 ¥" + finalPrice);
            }
        }
    }

    /**
     * 竞拍取消通知：全部出价用户各收一条（type=3）
     *
     * @param itemId   拍品ID
     * @param itemName 拍品名
     */
    @Override
    public void notifyAuctionCancelled(Long itemId, String itemName) {
        List<Bid> bids = bidMapper.selectList(
                new LambdaQueryWrapper<Bid>().eq(Bid::getItemId, itemId));
        Set<Long> userIds = bids.stream().map(Bid::getUserId).collect(Collectors.toSet());
        for (Long uid : userIds) {
            create(uid, itemId, 3, "竞拍『" + itemName + "』已被主播取消");
        }
    }
}
