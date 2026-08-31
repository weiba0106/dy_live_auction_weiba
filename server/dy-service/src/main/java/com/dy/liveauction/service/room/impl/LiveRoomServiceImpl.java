package com.dy.liveauction.service.room.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.entity.LiveRoom;
import com.dy.liveauction.dao.mapper.LiveRoomMapper;
import com.dy.liveauction.service.room.LiveRoomService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * 直播间服务实现 — CRUD + 开播状态切换
 *
 * 状态约定：1=未开播 2=直播中 3=已停播；拍品创建要求直播间处于 2
 * 所有写操作都先经 mustGetMyRoom 完成存在性 + 归属双重校验
 */
@Service
@RequiredArgsConstructor
public class LiveRoomServiceImpl implements LiveRoomService {

    private final LiveRoomMapper liveRoomMapper;

    /**
     * 创建直播间
     *
     * 业务流程：
     *   1. 唯一性检查：一个主播只能有一个直播间
     *   2. 字段缺省处理（标题缺省“我的直播间”，其余缺省空串）
     *   3. 初始状态未开播（status=1）
     *
     * @param merchantId 主播ID
     * @param title      标题
     * @param coverImage 封面图
     * @param videoUrl   视频流地址
     * @param notice     公告
     * @return 创建的直播间
     */
    @Override
    @Transactional
    public LiveRoom createRoom(Long merchantId, String title, String coverImage, String videoUrl, String notice) {
        LiveRoom exist = liveRoomMapper.selectOne(
                new LambdaQueryWrapper<LiveRoom>().eq(LiveRoom::getMerchantId, merchantId));
        if (exist != null) {
            throw new BizException(400, "您已创建过直播间，不能重复创建");
        }
        LiveRoom room = new LiveRoom();
        room.setMerchantId(merchantId);
        room.setTitle(title != null ? title : "我的直播间");
        room.setCoverImage(coverImage != null ? coverImage : "");
        room.setVideoUrl(videoUrl != null ? videoUrl : "");
        room.setNotice(notice != null ? notice : "");
        room.setStatus(1);  // 未开播
        liveRoomMapper.insert(room);
        return room;
    }

    /**
     * 修改直播间信息（部分更新，null 字段保留原值）
     *
     * @param roomId     直播间ID
     * @param merchantId 主播ID
     * @param title      标题
     * @param coverImage 封面图
     * @param videoUrl   视频流地址
     * @param notice     公告
     */
    @Override
    @Transactional
    public void updateRoom(Long roomId, Long merchantId, String title, String coverImage, String videoUrl, String notice) {
        LiveRoom room = mustGetMyRoom(roomId, merchantId);
        if (title != null) room.setTitle(title);
        if (coverImage != null) room.setCoverImage(coverImage);
        if (videoUrl != null) room.setVideoUrl(videoUrl);
        if (notice != null) room.setNotice(notice);
        liveRoomMapper.updateById(room);
    }

    /**
     * 开播：校验未在播后置 status=2（拍品发布的前置条件）
     *
     * @param roomId     直播间ID
     * @param merchantId 主播ID
     */
    @Override
    @Transactional
    public void startLive(Long roomId, Long merchantId) {
        LiveRoom room = mustGetMyRoom(roomId, merchantId);
        if (room.getStatus() == 2) {
            throw new BizException(400, "直播间已在直播中");
        }
        room.setStatus(2);
        liveRoomMapper.updateById(room);
    }

    /**
     * 停播：校验正在播后置 status=3
     *
     * @param roomId     直播间ID
     * @param merchantId 主播ID
     */
    @Override
    @Transactional
    public void stopLive(Long roomId, Long merchantId) {
        LiveRoom room = mustGetMyRoom(roomId, merchantId);
        if (room.getStatus() != 2) {
            throw new BizException(400, "直播间未在直播中");
        }
        room.setStatus(3);
        liveRoomMapper.updateById(room);
    }

    /**
     * 查询主播自己的直播间，未创建返回 null
     *
     * @param merchantId 主播ID
     * @return 直播间
     */
    @Override
    public LiveRoom getMyRoom(Long merchantId) {
        return liveRoomMapper.selectOne(
                new LambdaQueryWrapper<LiveRoom>().eq(LiveRoom::getMerchantId, merchantId));
    }

    /**
     * 查询全部开播中（status=2）的直播间
     *
     * @return 直播间列表
     */
    @Override
    public List<LiveRoom> getLiveRooms() {
        return liveRoomMapper.selectList(
                new LambdaQueryWrapper<LiveRoom>().eq(LiveRoom::getStatus, 2));
    }

    /**
     * 加载直播间并校验：不存在抛 404，非本人抛 403
     *
     * @param roomId     直播间ID
     * @param merchantId 主播ID
     * @return 直播间实体
     */
    private LiveRoom mustGetMyRoom(Long roomId, Long merchantId) {
        LiveRoom room = liveRoomMapper.selectById(roomId);
        if (room == null) {
            throw new BizException(404, "直播间不存在");
        }
        if (!room.getMerchantId().equals(merchantId)) {
            throw new BizException(403, "无权操作此直播间");
        }
        return room;
    }
}
