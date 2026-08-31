package com.dy.liveauction.api.controller;

import com.dy.liveauction.common.result.Result;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.Order;
import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.service.auction.AuctionService;
import com.dy.liveauction.service.auction.dto.AuctionCreateRequest;
import com.dy.liveauction.service.auction.dto.AuctionDetailVO;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import javax.servlet.http.HttpServletRequest;
import java.util.List;

/**
 * 主播端 PC 后台控制器 — 仅 MERCHANT 角色可访问（JwtAuthFilter 对 /api/admin/** 鉴权）
 *
 * 涵盖链路：发布拍品 -> 修改规则（仅未开始）-> 开始竞拍 -> 取消竞拍 -> 查看成交订单
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AuctionAdminController {

    private final AuctionService auctionService;
    private final OrderMapper orderMapper;

    /**
     * 发布拍品：校验竞拍规则与直播间状态后创建（PENDING 待开始），
     * 事务提交后异步初始化 Redis 裁决层状态
     *
     * @param req     拍品创建请求（规则配置）
     * @param request Servlet 请求（取主播 userId）
     * @return 创建的拍品实体
     */
    @PostMapping("/auction")
    public Result<AuctionItem> create(@RequestBody AuctionCreateRequest req, HttpServletRequest request) {
        Long merchantId = (Long) request.getAttribute("userId");
        return Result.ok(auctionService.createAuction(merchantId, req));
    }

    /**
     * 修改未开始的拍品规则：仅 PENDING 状态可改，开拍后规则锁定
     *
     * @param id      拍品ID
     * @param req     新的规则配置
     * @param request Servlet 请求
     * @return 无数据体
     */
    @PutMapping("/auction/{id}")
    public Result<Void> update(@PathVariable Long id, @RequestBody AuctionCreateRequest req,
                               HttpServletRequest request) {
        auctionService.updateAuction(id, merchantId(request), req);
        return Result.ok();
    }

    /**
     * 我发布的拍品分页列表
     *
     * @param page    页码（1 起始）
     * @param size    每页大小
     * @param request Servlet 请求
     * @return 分页结果
     */
    @GetMapping("/auctions")
    public Result<?> myAuctions(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size,
            HttpServletRequest request) {
        Long merchantId = (Long) request.getAttribute("userId");
        return Result.ok(auctionService.pageMyAuctions(merchantId, page, size));
    }

    /**
     * 拍品详情（主播视角，含报名人数等运营信息）
     *
     * @param id      拍品ID
     * @param request Servlet 请求
     * @return 拍品详情 VO
     */
    @GetMapping("/auction/{id}")
    public Result<AuctionDetailVO> detail(@PathVariable Long id, HttpServletRequest request) {
        return Result.ok(auctionService.getMerchantDetail(id, merchantId(request)));
    }

    /**
     * 开始竞拍：PENDING -> ACTIVE，计算实际结束时间、初始化 Redis 裁决层、
     * 关闭报名；状态变更通过 CAS 防并发重复开拍
     *
     * @param id      拍品ID
     * @param request Servlet 请求
     * @return 无数据体
     */
    @PostMapping("/auction/{id}/start")
    public Result<Void> start(@PathVariable Long id, HttpServletRequest request) {
        auctionService.startAuction(id, merchantId(request));
        return Result.ok();
    }

    /**
     * 取消竞拍：待开始直接取消；进行中需先原子关拍再取消，
     * 已报名用户的保证金全部释放
     *
     * @param id      拍品ID
     * @param reason  取消原因
     * @param request Servlet 请求
     * @return 无数据体
     */
    @PostMapping("/auction/{id}/cancel")
    public Result<Void> cancel(@PathVariable Long id, @RequestParam String reason,
                               HttpServletRequest request) {
        auctionService.cancelAuction(id, merchantId(request), reason);
        return Result.ok();
    }

    /**
     * 我卖出的订单列表（卖家视角），按创建时间倒序
     *
     * @param request Servlet 请求
     * @return 订单列表
     */
    @GetMapping("/orders")
    public Result<List<Order>> myOrders(HttpServletRequest request) {
        Long merchantId = (Long) request.getAttribute("userId");
        return Result.ok(orderMapper.selectList(
                new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Order>()
                        .eq(Order::getSellerId, merchantId)
                        .orderByDesc(Order::getId)));
    }

    /**
     * 从请求属性中提取主播ID（由 JwtAuthFilter 写入）
     *
     * @param request Servlet 请求
     * @return 主播用户ID
     */
    private Long merchantId(HttpServletRequest request) {
        return (Long) request.getAttribute("userId");
    }
}
