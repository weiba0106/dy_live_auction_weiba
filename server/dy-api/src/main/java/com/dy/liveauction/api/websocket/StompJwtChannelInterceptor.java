package com.dy.liveauction.api.websocket;

import com.dy.liveauction.common.enums.UserRole;
import com.dy.liveauction.service.auth.JwtUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * STOMP 入站消息 JWT 拦截器 — WebSocket 链路的鉴权入口
 *
 * 处理规则：
 *   - 仅拦截 CONNECT 帧；SUBSCRIBE/SEND 依赖会话已建立的信任
 *   - 未携带 Authorization 头不报错（允许匿名订阅公开房间消息），
 *     但携带了就必须合法，否则拒绝建连
 *   - 校验通过后将 userId 写入 STOMP Principal，
 *     后续 @MessageMapping 可直接拿到会话身份（用于 WS 出价）
 */
@Component
@RequiredArgsConstructor
public class StompJwtChannelInterceptor implements ChannelInterceptor {

    private final JwtUtils jwtUtils;

    /**
     * 消息发送前拦截：仅对 CONNECT 帧校验 Authorization 头中的 Bearer JWT，
     * 成功后把 userId 绑定为会话 Principal
     *
     * @param message 入站消息
     * @param channel 消息通道
     * @return 放行原消息；非法 token/格式/角色则抛 MessageDeliveryException 拒绝建连
     */
    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor =
                MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() != StompCommand.CONNECT) {
            return message;
        }

        String authorization = accessor.getFirstNativeHeader("Authorization");
        if (!StringUtils.hasText(authorization)) {
            return message;
        }
        if (!authorization.startsWith("Bearer ")) {
            throw new MessageDeliveryException("Invalid STOMP authorization");
        }

        String token = authorization.substring(7);
        if (!jwtUtils.validateToken(token)) {
            throw new MessageDeliveryException("Invalid STOMP token");
        }
        try {
            var claims = jwtUtils.parseToken(token);
            Integer role = claims.get("role", Integer.class);
            if (!isKnownRole(role)) {
                throw new MessageDeliveryException("Invalid STOMP role");
            }
            String userId = String.valueOf(Long.valueOf(claims.getSubject()));
            accessor.setUser(() -> userId);
            return message;
        } catch (MessageDeliveryException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new MessageDeliveryException(message, e);
        }
    }

    /**
     * 校验 JWT 中的 role 是否为已知角色（MERCHANT/USER），防伪造 token
     *
     * @param role JWT 声明中的角色码
     * @return true=合法角色
     */
    private boolean isKnownRole(Integer role) {
        return role != null && (role == UserRole.MERCHANT.getCode()
                || role == UserRole.USER.getCode());
    }
}
