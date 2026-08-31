package com.dy.liveauction.api.controller;

import com.dy.liveauction.common.result.Result;
import com.dy.liveauction.dao.entity.LiveRoom;
import com.dy.liveauction.service.room.LiveRoomService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import java.util.List;

/**
 * 直播间管理控制器 — 主播侧接口（/api/admin/** 需 MERCHANT 角色）；
 * 其中 GET /live 为公开浏览接口供用户端使用；
 * 直播间ID 同时是 WebSocket 房间广播的隔离单位（/topic/auction/{roomId}）
 */
@RestController
@RequestMapping("/api/admin/room")
@RequiredArgsConstructor
public class LiveRoomController {

    private final LiveRoomService liveRoomService;

    /**
     * 创建直播间（初始状态为未开播）
     *
     * @param title      直播间标题
     * @param coverImage 封面图地址（可空）
     * @param videoUrl   直播流地址（可空）
     * @param notice     公告（可空）
     * @param request    Servlet 请求（取主播 userId）
     * @return 创建的直播间实体
     */
    @PostMapping
    public Result<LiveRoom> create(@RequestParam String title,
                                    @RequestParam(required = false) String coverImage,
                                    @RequestParam(required = false) String videoUrl,
                                    @RequestParam(required = false) String notice,
                                    HttpServletRequest request) {
        Long merchantId = (Long) request.getAttribute("userId");
        return Result.ok(liveRoomService.createRoom(merchantId, title, coverImage, videoUrl, notice));
    }

    /**
     * 修改直播间信息：仅允许修改自己创建的直播间，传 null 字段不更新
     *
     * @param id         直播间ID
     * @param title      新标题（可空）
     * @param coverImage 新封面（可空）
     * @param videoUrl   新直播流地址（可空）
     * @param notice     新公告（可空）
     * @param request    Servlet 请求
     * @return 无数据体
     */
    @PutMapping("/{id}")
    public Result<Void> update(@PathVariable Long id,
                                @RequestParam(required = false) String title,
                                @RequestParam(required = false) String coverImage,
                                @RequestParam(required = false) String videoUrl,
                                @RequestParam(required = false) String notice,
                                HttpServletRequest request) {
        Long merchantId = (Long) request.getAttribute("userId");
        liveRoomService.updateRoom(id, merchantId, title, coverImage, videoUrl, notice);
        return Result.ok();
    }

    /**
     * 开播：OFFLINE -> LIVE，之后该直播间才能发布/开始拍品
     *
     * @param id      直播间ID
     * @param request Servlet 请求
     * @return 无数据体
     */
    @PostMapping("/{id}/start")
    public Result<Void> start(@PathVariable Long id, HttpServletRequest request) {
        Long merchantId = (Long) request.getAttribute("userId");
        liveRoomService.startLive(id, merchantId);
        return Result.ok();
    }

    /**
     * 下播：LIVE -> ENDED；未结束的拍品应在下播前处理
     *
     * @param id      直播间ID
     * @param request Servlet 请求
     * @return 无数据体
     */
    @PostMapping("/{id}/stop")
    public Result<Void> stop(@PathVariable Long id, HttpServletRequest request) {
        Long merchantId = (Long) request.getAttribute("userId");
        liveRoomService.stopLive(id, merchantId);
        return Result.ok();
    }

    /**
     * 查询我的直播间（一个主播当前使用的直播间）
     *
     * @param request Servlet 请求
     * @return 直播间实体，不存在返回 null
     */
    @GetMapping
    public Result<LiveRoom> myRoom(HttpServletRequest request) {
        Long merchantId = (Long) request.getAttribute("userId");
        return Result.ok(liveRoomService.getMyRoom(merchantId));
    }

    /**
     * 所有直播中的直播间列表（公开，用户端首页浏览用）
     *
     * @return 直播中的直播间列表
     */
    @GetMapping("/live")
    public Result<List<LiveRoom>> liveRooms() {
        return Result.ok(liveRoomService.getLiveRooms());
    }
}
