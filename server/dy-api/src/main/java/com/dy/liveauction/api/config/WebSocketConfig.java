package com.dy.liveauction.api.config;

import com.dy.liveauction.api.websocket.StompJwtChannelInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

/**
 * WebSocket/STOMP 配置 — 实时出价推送的基础设施
 *
 * 设计要点：
 *   - 端点 /ws 开启 SockJS 降级（长轮询兜底），前端直连 STOMP 或降级均能工作
 *   - 入站消息拦截器 StompJwtChannelInterceptor 在 CONNECT 帧校验 JWT，
 *     未认证会话无法订阅房间消息或发送出价
 *   - 目的地前缀：/app 接收客户端消息（如出价），/topic 广播（房间级），
 *     /user 点对点
 */
@Configuration
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private final StompJwtChannelInterceptor stompJwtChannelInterceptor;

    /**
     * 注册入站通道拦截器，对 CONNECT/SUBSCRIBE/SEND 帧统一做 JWT 校验
     *
     * @param registration 入站通道注册器
     */
    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(stompJwtChannelInterceptor);
    }

    /**
     * 配置简易消息代理：/topic 与 /queue 前缀由内置 Broker 广播，
     * /app 前缀路由到 @MessageMapping 控制器
     *
     * @param registry 消息代理注册器
     */
    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic", "/queue");
        registry.setApplicationDestinationPrefixes("/app");
        registry.setUserDestinationPrefix("/user");
    }

    /**
     * 注册 STOMP 端点，允许跨域并启用 SockJS 降级传输
     *
     * @param registry 端点注册器
     */
    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*")
                .withSockJS();
    }
}
