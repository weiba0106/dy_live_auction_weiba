package com.dy.liveauction.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 直播间实体 — 对应 live_rooms 表
 *
 * 业务规则：
 *   - 一个主播（merchantId）可创建多个直播间
 *   - status 见 LiveRoomStatus 枚举，拍品创建要求直播间处于 LIVE(2)
 *   - 同时是 WebSocket 房间级广播的隔离单位（/topic/auction/{roomId}）
 */
@Data
@TableName("live_rooms")
public class LiveRoom {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    private Long merchantId;
    private String title;
    private String coverImage;
    private Integer status;
    private String videoUrl;
    private String notice;
}
