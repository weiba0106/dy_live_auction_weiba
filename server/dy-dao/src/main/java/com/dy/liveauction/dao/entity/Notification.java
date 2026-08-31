package com.dy.liveauction.dao.entity;

import com.baomidou.mybatisplus.annotation.*;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 站内通知实体 — 对应 notifications 表
 *
 * 由 NotificationService 写入（被超越、竞拍结束、获胜等），
 * type 见 NotificationType 枚举；isRead=1 表示已读
 */
@Data
@TableName("notifications")
public class Notification {

    @TableId(type = IdType.AUTO)
    private Long id;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createdAt;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updatedAt;

    private Long userId;
    private Long itemId;
    private Integer type;
    private String content;
    private Integer isRead;
}
