package com.dy.liveauction.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.dy.liveauction.dao.entity.LiveRoom;
import org.apache.ibatis.annotations.Mapper;

/**
 * 直播间 Mapper — 仅使用 MyBatis-Plus 通用 CRUD，
 * 开播/关播等状态变更由 LiveRoomServiceImpl 通过 updateById 完成
 */
@Mapper
public interface LiveRoomMapper extends BaseMapper<LiveRoom> {
}
