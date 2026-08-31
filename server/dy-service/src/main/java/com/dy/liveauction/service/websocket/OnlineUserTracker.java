package com.dy.liveauction.service.websocket;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 在线用户追踪器（内存版）
 * 跟踪每个直播间有多少在线用户，通过 WebSocket 连接/断开来计数
 */
@Slf4j
@Component
public class OnlineUserTracker {

    /** roomId -> sessionId集合 */
    private final Map<Long, Set<String>> roomSessions = new ConcurrentHashMap<>();
    /** sessionId -> roomId */
    private final Map<String, Long> sessionRoom = new ConcurrentHashMap<>();

    /**
     * 用户加入房间：维护 session↔room 双向映射
     * 重复订阅同房间直接忽略（SockJS 长轮询/客户端重订阅会重复发 SUBSCRIBE 帧）；
     * 换房间时先从旧房间移除再计入新房间
     *
     * @param sessionId WS 会话ID
     * @param roomId    直播间ID
     */
    public void userJoined(String sessionId, Long roomId) {
        // 已跟踪的 session 忽略重复订阅（StompJS 内部可能多次发送 SUBSCRIBE 帧）
        Long existingRoom = sessionRoom.get(sessionId);
        if (existingRoom != null) {
            if (existingRoom.equals(roomId)) return; // 同一房间，忽略
            // 换了房间，先从旧房间移除
            Set<String> oldSessions = roomSessions.get(existingRoom);
            if (oldSessions != null) {
                oldSessions.remove(sessionId);
                if (oldSessions.isEmpty()) roomSessions.remove(existingRoom);
            }
        }
        sessionRoom.put(sessionId, roomId);
        roomSessions.computeIfAbsent(roomId, k -> ConcurrentHashMap.newKeySet()).add(sessionId);
        log.info("用户加入房间: session={}, room={}, 在线人数={}", sessionId, roomId, getOnlineCount(roomId));
    }

    /**
     * 用户离开房间：清理双向映射，空房间集合及时移除
     *
     * @param sessionId WS 会话ID
     * @return 离开的房间ID，未跟踪过返回 null
     */
    public Long userLeft(String sessionId) {
        Long roomId = sessionRoom.remove(sessionId);
        if (roomId != null) {
            Set<String> sessions = roomSessions.get(roomId);
            if (sessions != null) {
                sessions.remove(sessionId);
                if (sessions.isEmpty()) roomSessions.remove(roomId);
            }
            log.info("用户离开房间: session={}, room={}, 在线人数={}", sessionId, roomId, getOnlineCount(roomId));
        }
        return roomId;
    }

    /**
     * 查询房间在线人数（按 session 去重后的数量）
     *
     * @param roomId 直播间ID
     * @return 在线人数
     */
    public int getOnlineCount(Long roomId) {
        Set<String> sessions = roomSessions.get(roomId);
        return sessions == null ? 0 : sessions.size();
    }
}
