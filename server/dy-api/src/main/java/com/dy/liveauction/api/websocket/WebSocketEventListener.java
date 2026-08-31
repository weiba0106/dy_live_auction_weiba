package com.dy.liveauction.api.websocket;

import com.dy.liveauction.service.websocket.OnlineUserTracker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;
import org.springframework.web.socket.messaging.SessionSubscribeEvent;

import java.util.Map;

/**
 * WebSocket 会话事件监听器 — 在线人数统计的驱动入口
 *
 * 工作机制：
 *   - 会话订阅 /topic/auction/{roomId} 时记为进房，断连时记为离房
 *   - 进/离房后向该房间广播 ONLINE 事件，房间内实时看到人数变化
 *   - SockJS 长轮询会重复触发订阅事件，去重由 OnlineUserTracker 内部完成
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebSocketEventListener {

    private final OnlineUserTracker tracker;
    private final SimpMessagingTemplate messagingTemplate;

    /**
     * 会话订阅事件：解析目的地判断是否进入拍品房间，
     * 是则登记进房并广播最新在线人数
     *
     * @param event 订阅事件（含 sessionId 与 destination）
     */
    @EventListener
    public void handleSubscribe(SessionSubscribeEvent event) {
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(event.getMessage());
        String sessionId = accessor.getSessionId();
        String destination = accessor.getDestination();

        if (destination != null && destination.startsWith("/topic/auction/")) {
            try {
                Long roomId = Long.parseLong(destination.replace("/topic/auction/", ""));
                tracker.userJoined(sessionId, roomId);
                broadcastOnlineCount(roomId);
            } catch (NumberFormatException ignored) {}
        }
    }

    /**
     * 会话断连事件：从 tracker 中移除该会话并反查其所在房间，
     * 有则广播更新后的在线人数
     *
     * @param event 断连事件
     */
    @EventListener
    public void handleDisconnect(SessionDisconnectEvent event) {
        String sessionId = event.getSessionId();
        Long roomId = tracker.userLeft(sessionId);
        if (roomId != null) {
            broadcastOnlineCount(roomId);
        }
    }

    /**
     * 向房间广播最新在线人数（ONLINE 事件）
     *
     * @param roomId 直播间ID
     */
    private void broadcastOnlineCount(Long roomId) {
        int count = tracker.getOnlineCount(roomId);
        messagingTemplate.convertAndSend("/topic/auction/" + roomId,
                Map.of("type", "ONLINE", "count", count, "roomId", roomId));
    }
}
