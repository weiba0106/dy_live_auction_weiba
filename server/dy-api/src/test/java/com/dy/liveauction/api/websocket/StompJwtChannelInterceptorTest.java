package com.dy.liveauction.api.websocket;

import com.dy.liveauction.common.enums.UserRole;
import com.dy.liveauction.service.auth.JwtUtils;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;

import java.security.Principal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class StompJwtChannelInterceptorTest {

    private final JwtUtils jwtUtils = new JwtUtils();
    private final StompJwtChannelInterceptor interceptor =
            new StompJwtChannelInterceptor(jwtUtils);
    private final MessageChannel channel = mock(MessageChannel.class);

    @Test
    void validBearerConnectCreatesUserPrincipal() {
        Message<byte[]> connect = connect("Bearer " +
                jwtUtils.generateToken(9L, "buyer", UserRole.USER.getCode()));

        Message<?> result = interceptor.preSend(connect, channel);

        Principal principal = StompHeaderAccessor.wrap(result).getUser();
        assertThat(principal).isNotNull();
        assertThat(principal.getName()).isEqualTo("9");
    }

    @Test
    void anonymousConnectRemainsAllowedForSubscriptions() {
        Message<byte[]> connect = connect(null);

        Message<?> result = interceptor.preSend(connect, channel);

        assertThat(result).isSameAs(connect);
        assertThat(StompHeaderAccessor.wrap(result).getUser()).isNull();
    }

    @Test
    void invalidBearerConnectIsRejected() {
        assertThatThrownBy(() -> interceptor.preSend(connect("Bearer invalid"), channel))
                .isInstanceOf(RuntimeException.class);
    }

    @Test
    void unknownRoleConnectIsRejected() {
        String token = jwtUtils.generateToken(9L, "unknown", 99);

        assertThatThrownBy(() -> interceptor.preSend(connect("Bearer " + token), channel))
                .isInstanceOf(RuntimeException.class);
    }

    private Message<byte[]> connect(String authorization) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.CONNECT);
        accessor.setLeaveMutable(true);
        if (authorization != null) {
            accessor.setNativeHeader("Authorization", authorization);
        }
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }
}
