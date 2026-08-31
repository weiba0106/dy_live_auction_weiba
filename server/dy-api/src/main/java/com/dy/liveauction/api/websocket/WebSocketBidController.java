package com.dy.liveauction.api.websocket;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.service.auction.AuctionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.handler.annotation.MessageMapping;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Controller;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.Map;

/**
 * WebSocket 出价控制器 — STOMP 出价通道（客户端发送到 /app/bid）
 *
 * 身份来源：StompJwtChannelInterceptor 在 CONNECT 时写入的 Principal，
 * 未认证的会话 principal 为 null，直接拒绝出价
 */
@Slf4j
@Controller
@RequiredArgsConstructor
public class WebSocketBidController {

    private final AuctionService auctionService;

    /**
     * 处理 WS 出价消息：payload 需携带 itemId/amount/requestId，
     * 复用与 REST 出价完全相同的 placeBid 链路（幂等/裁决/广播一致）
     *
     * @param payload   出价消息体
     * @param principal 会话身份（userId 字符串），未认证时为 null
     * @throws BizException 未登录或出价校验失败时抛出
     */
    @MessageMapping("/bid")
    public void handleBid(@Payload Map<String, Object> payload, Principal principal) {
        if (principal == null) throw new BizException(ErrorCode.UNAUTHORIZED);

        Long itemId = Long.valueOf(payload.get("itemId").toString());
        Long userId = Long.valueOf(principal.getName());
        BigDecimal amount = new BigDecimal(payload.get("amount").toString());
        String requestId = payload.get("requestId") == null ? null : payload.get("requestId").toString();

        log.info("WS 出价: itemId={}, userId={}, amount={}, requestId={}",
                itemId, userId, amount, requestId);
        auctionService.placeBid(itemId, userId, amount, requestId);
    }
}
