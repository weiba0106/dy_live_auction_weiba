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

@Component
@RequiredArgsConstructor
public class StompJwtChannelInterceptor implements ChannelInterceptor {

    private final JwtUtils jwtUtils;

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

    private boolean isKnownRole(Integer role) {
        return role != null && (role == UserRole.MERCHANT.getCode()
                || role == UserRole.USER.getCode());
    }
}
