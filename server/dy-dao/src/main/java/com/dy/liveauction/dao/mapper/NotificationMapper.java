package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.Notification;
import org.apache.ibatis.annotations.Mapper;

/**
 * 站内通知 Mapper — 仅使用 MyBatis-Plus 通用 CRUD，
 * 通知写入由 NotificationServiceImpl 完成，读取/标已读由用户端接口完成
 */
@Mapper
public interface NotificationMapper extends BaseMapper<Notification> {
}
