package com.dy.liveauction.api.controller;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.common.result.Result;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.Bid;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.service.auction.AuctionService;
import com.dy.liveauction.service.auction.dto.AuctionDetailVO;
import com.dy.liveauction.service.auction.dto.BidRequest;
import com.dy.liveauction.service.auction.dto.BidResultVO;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.order.OrderService;
import com.dy.liveauction.service.payment.PaymentService;
import com.dy.liveauction.service.payment.dto.PaymentRequest;
import com.dy.liveauction.service.payment.dto.PaymentResultVO;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import com.dy.liveauction.service.registration.dto.RegistrationVO;
import lombok.RequiredArgsConstructor;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.util.*;

/**
 * 用户端 移动端接口
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AuctionUserController {

    private final AuctionService auctionService;
    private final BidMapper bidMapper;
    private final OrderService orderService;
    private final PaymentService paymentService;
    private final AuctionRegistrationService registrationService;
    private final RedissonClient redissonClient;

    /** 直播间竞拍商品列表 */
    @GetMapping("/room/{roomId}/auctions")
    public Result<List<AuctionDetailVO>> roomAuctions(@PathVariable Long roomId) {
        return Result.ok(auctionService.listByRoom(roomId));
    }

    /** 竞拍详情 */
    @GetMapping("/auction/{id}")
    public Result<AuctionDetailVO> detail(@PathVariable Long id, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        return Result.ok(userId == null ? auctionService.getDetail(id) : auctionService.getDetail(id, userId));
    }

    /** 出价 */
    @PostMapping("/auction/{id}/bid")
    public Result<BidResultVO> bid(@PathVariable Long id,
                                   @RequestBody BidRequest request,
                                   HttpServletRequest servletRequest) {
        Long userId = (Long) servletRequest.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(auctionService.placeBid(
                id, userId, request.getAmount(), request.getRequestId()));
    }

    @PostMapping("/auction/{id}/register")
    public Result<RegistrationVO> register(@PathVariable Long id, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(registrationService.register(id, userId));
    }

    @GetMapping("/auction/{id}/registration")
    /** Returns 200 with null data when the authenticated user has not registered. */
    public Result<RegistrationVO> registration(@PathVariable Long id, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(registrationService.get(id, userId));
    }

    @GetMapping("/user/registrations")
    public Result<List<RegistrationVO>> myRegistrations(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(registrationService.listByUser(userId));
    }

    /** 我的出价记录 */
    @GetMapping("/user/bids")
    public Result<List<Bid>> myBids(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(bidMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Bid>()
                        .eq(Bid::getUserId, userId)
                        .orderByDesc(Bid::getId)));
    }

    /** 我的订单（买家） */
    @GetMapping("/user/orders")
    public Result<List<Order>> myOrders(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(orderService.listByBuyer(userId));
    }

    @PostMapping("/order/{id}/pay")
    public Result<PaymentResultVO> pay(
            @PathVariable Long id,
            @RequestBody(required = false) PaymentRequest request,
            HttpServletRequest servletRequest) {
        Long userId = (Long) servletRequest.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(paymentService.pay(id, userId, request));
    }

    @GetMapping("/order/{id}/payment-status")
    public Result<PaymentResultVO> paymentStatus(
            @PathVariable Long id, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(paymentService.refresh(id, userId));
    }

    @PostMapping("/order/{id}/payment-simulation-result")
    public Result<PaymentResultVO> simulatePaymentResult(
            @PathVariable Long id,
            @RequestParam String result,
            HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(paymentService.simulateResult(id, userId, result));
    }

    /** 实时排行榜 Top 20 */
    @GetMapping("/auction/{id}/ranking")
    public Result<List<Map<String, Object>>> ranking(@PathVariable Long id) {
        RScoredSortedSet<String> set =
                redissonClient.getScoredSortedSet(
                        RedisBidAdjudicator.rankingKey(id), StringCodec.INSTANCE);
        Collection<String> topIds = set.valueRangeReversed(0, 19);
        List<Map<String, Object>> list = new ArrayList<>();
        int rank = 1;
        for (String userId : topIds) {
            Double score = set.getScore(userId);
            if (score == null) continue;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("rank", rank++);
            m.put("userId", Long.valueOf(userId));
            m.put("amount", BigDecimal.valueOf(score)
                    .movePointLeft(2)
                    .setScale(2));
            list.add(m);
        }
        return Result.ok(list);
    }
}
