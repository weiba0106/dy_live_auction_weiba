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
 * 用户端接口控制器 — 普通用户（买家）的全部操作入口
 *
 * 涵盖链路：浏览直播间/拍品 -> 报名缴保证金 -> 出价 -> 查看排行榜/出价记录 -> 支付订单
 * 身份来源：JwtAuthFilter 解析后写入 request attribute 的 userId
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

    /**
     * 直播间拍品列表：匿名可访问，展示该直播间全部拍品及实时状态
     *
     * @param roomId 直播间ID
     * @return 拍品详情列表
     */
    @GetMapping("/room/{roomId}/auctions")
    public Result<List<AuctionDetailVO>> roomAuctions(@PathVariable Long roomId) {
        return Result.ok(auctionService.listByRoom(roomId));
    }

    /**
     * 拍品详情：匿名返回基础信息；登录用户额外返回自己的报名状态
     *
     * @param id      拍品ID
     * @param request Servlet 请求（userId 可能为 null）
     * @return 拍品详情 VO
     */
    @GetMapping("/auction/{id}")
    public Result<AuctionDetailVO> detail(@PathVariable Long id, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        return Result.ok(userId == null ? auctionService.getDetail(id) : auctionService.getDetail(id, userId));
    }

    /**
     * 出价接口（DB 入口）：需已报名；携带 requestId 实现请求幂等，
     * 网络重试必须复用原值；内部根据配置走 Redis Lua 裁决或 DB-CAS 模式
     *
     * @param id             拍品ID
     * @param request        出价请求（amount + requestId）
     * @param servletRequest Servlet 请求（取登录态 userId）
     * @return 出价结果（新当前价/是否延时/是否成交等）
     */
    @PostMapping("/auction/{id}/bid")
    public Result<BidResultVO> bid(@PathVariable Long id,
                                   @RequestBody BidRequest request,
                                   HttpServletRequest servletRequest) {
        Long userId = (Long) servletRequest.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(auctionService.placeBid(
                id, userId, request.getAmount(), request.getRequestId()));
    }

    /**
     * 报名参拍：冻结起拍价 10% 的保证金，成功后才获得出价资格；
     * 开拍后报名关闭，重复报名/余额不足会报业务异常
     *
     * @param id      拍品ID
     * @param request Servlet 请求（取登录态 userId）
     * @return 报名记录（含保证金状态）
     */
    @PostMapping("/auction/{id}/register")
    public Result<RegistrationVO> register(@PathVariable Long id, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(registrationService.register(id, userId));
    }

    /**
     * 查询当前用户对某拍品的报名状态，未报名时返回 data=null（HTTP 200）
     *
     * @param id      拍品ID
     * @param request Servlet 请求（取登录态 userId）
     * @return 报名记录，未报名返回 null
     */
    @GetMapping("/auction/{id}/registration")
    public Result<RegistrationVO> registration(@PathVariable Long id, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(registrationService.get(id, userId));
    }

    /**
     * 我的报名记录列表，按报名时间倒序
     *
     * @param request Servlet 请求（取登录态 userId）
     * @return 当前用户全部报名记录
     */
    @GetMapping("/user/registrations")
    public Result<List<RegistrationVO>> myRegistrations(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(registrationService.listByUser(userId));
    }

    /**
     * 我的出价记录，按出价时间倒序
     *
     * @param request Servlet 请求（取登录态 userId）
     * @return 当前用户全部出价记录
     */
    @GetMapping("/user/bids")
    public Result<List<Bid>> myBids(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(bidMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Bid>()
                        .eq(Bid::getUserId, userId)
                        .orderByDesc(Bid::getId)));
    }

    /**
     * 我的订单（买家视角），按创建时间倒序
     *
     * @param request Servlet 请求（取登录态 userId）
     * @return 当前用户作为买家的全部订单
     */
    @GetMapping("/user/orders")
    public Result<List<Order>> myOrders(HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(orderService.listByBuyer(userId));
    }

    /**
     * 发起支付：创建/复用未完成支付单，扣尾款并流转订单状态；
     * 重复点击支付幂等，返回同一支付单
     *
     * @param id             订单ID
     * @param request        支付请求（可空，模拟支付控制字段）
     * @param servletRequest Servlet 请求（取登录态 userId）
     * @return 支付结果（含订单与保证金最新状态）
     */
    @PostMapping("/order/{id}/pay")
    public Result<PaymentResultVO> pay(
            @PathVariable Long id,
            @RequestBody(required = false) PaymentRequest request,
            HttpServletRequest servletRequest) {
        Long userId = (Long) servletRequest.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(paymentService.pay(id, userId, request));
    }

    /**
     * 主动刷新支付状态：重新查订单/支付单并处理临界态
     * （支付确认中/待关闭的订单会在此被推进到终态）
     *
     * @param id      订单ID
     * @param request Servlet 请求（取登录态 userId）
     * @return 最新支付结果
     */
    @GetMapping("/order/{id}/payment-status")
    public Result<PaymentResultVO> paymentStatus(
            @PathVariable Long id, HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(paymentService.refresh(id, userId));
    }

    /**
     * 修改模拟支付结果（仅演示环境）：模拟渠道回调成功/处理中/失败，
     * 用于验收支付临界态场景；生产环境该开关必须关闭
     *
     * @param id      订单ID
     * @param result  模拟结果：SUCCESS/PROCESSING/FAILED
     * @param request Servlet 请求（取登录态 userId）
     * @return 模拟后的支付结果
     */
    @PostMapping("/order/{id}/payment-simulation-result")
    public Result<PaymentResultVO> simulatePaymentResult(
            @PathVariable Long id,
            @RequestParam String result,
            HttpServletRequest request) {
        Long userId = (Long) request.getAttribute("userId");
        if (userId == null) throw new BizException(ErrorCode.UNAUTHORIZED);
        return Result.ok(paymentService.simulateResult(id, userId, result));
    }

    /**
     * 实时排行榜 Top 20：直接读 Redis ZSet（score=出价金额分），
     * 倒序取前 20 名；score 以“分”存储，返回前除以 100 转为元
     *
     * @param id 拍品ID
     * @return 排名列表：{rank, userId, amount}
     */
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
