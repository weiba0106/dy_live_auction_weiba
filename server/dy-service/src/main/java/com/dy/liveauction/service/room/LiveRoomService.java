package com.dy.liveauction.service.room;

import com.dy.liveauction.dao.entity.LiveRoom;
import java.util.List;

/**
 * 直播间服务接口 — 直播间 CRUD 与开播状态管理
 * 一个主播只能有一个直播间（创建时唯一性校验）
 */
public interface LiveRoomService {

    /**
     * 创建直播间（字段可缺省，缺省用默认值，初始状态未开播）
     *
     * @param merchantId 主播ID
     * @param title      标题
     * @param coverImage 封面图
     * @param videoUrl   视频流地址
     * @param notice     公告
     * @return 创建的直播间
     */
    LiveRoom createRoom(Long merchantId, String title, String coverImage, String videoUrl, String notice);

    /**
     * 修改直播间信息（部分更新，null 字段不改）
     *
     * @param roomId     直播间ID
     * @param merchantId 主播ID（归属校验）
     * @param title      标题
     * @param coverImage 封面图
     * @param videoUrl   视频流地址
     * @param notice     公告
     */
    void updateRoom(Long roomId, Long merchantId, String title, String coverImage, String videoUrl, String notice);

    /**
     * 开播（status 1/3 → 2），已在播拒绝
     *
     * @param roomId     直播间ID
     * @param merchantId 主播ID
     */
    void startLive(Long roomId, Long merchantId);

    /**
     * 停播（status 2 → 3），未在播拒绝
     *
     * @param roomId     直播间ID
     * @param merchantId 主播ID
     */
    void stopLive(Long roomId, Long merchantId);

    /**
     * 查询主播自己的直播间
     *
     * @param merchantId 主播ID
     * @return 直播间，未创建返回 null
     */
    LiveRoom getMyRoom(Long merchantId);

    /**
     * 查询全部开播中的直播间（用户端列表页）
     *
     * @return 开播中直播间列表
     */
    List<LiveRoom> getLiveRooms();
}
