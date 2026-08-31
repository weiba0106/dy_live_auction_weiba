package com.dy.liveauction.service.auction;

import com.baomidou.mybatisplus.core.metadata.IPage;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.service.auction.dto.AuctionCreateRequest;
import com.dy.liveauction.service.auction.dto.AuctionDetailVO;
import com.dy.liveauction.service.auction.dto.BidResultVO;

import java.math.BigDecimal;
import java.util.List;

/**
 * 竞拍核心服务接口 — 拍品全生命周期 + 出价入口
 *
 * 职责边界：
 *   - 拍品 CRUD 与生命周期（创建/修改/开始/结束/取消）
 *   - 出价统一入口 placeBid（REST 与 WS 共用，内部按配置分发到
 *     Redis Lua 裁决或 DB-CAS 模式）
 *   - 报名/结算/通知等副作用通过 Spring Event 与独立服务解耦
 */
public interface AuctionService {

    /**
     * 发布拍品
     *
     * @param merchantId 主播ID
     * @param req        创建请求（规则配置）
     * @return 创建的拍品实体（PENDING 状态）
     */
    AuctionItem createAuction(Long merchantId, AuctionCreateRequest req);

    /**
     * 修改未开始的拍品规则，开拍后规则锁定不可改
     *
     * @param itemId     拍品ID
     * @param merchantId 主播ID（归属校验）
     * @param req        新的规则配置
     */
    void updateAuction(Long itemId, Long merchantId, AuctionCreateRequest req);

    /**
     * 查看拍品详情（匿名，无报名状态）
     *
     * @param itemId 拍品ID
     * @return 拍品详情 VO
     */
    AuctionDetailVO getDetail(Long itemId);

    /**
     * 查看拍品详情（登录用户，附带本人报名状态）
     *
     * @param itemId 拍品ID
     * @param userId 当前用户ID
     * @return 拍品详情 VO
     */
    AuctionDetailVO getDetail(Long itemId, Long userId);

    /**
     * 主播视角拍品详情，校验拍品归属后才返回
     *
     * @param itemId     拍品ID
     * @param merchantId 主播ID
     * @return 拍品详情 VO
     */
    AuctionDetailVO getMerchantDetail(Long itemId, Long merchantId);

    /**
     * 某直播间下的拍品列表
     *
     * @param roomId 直播间ID
     * @return 拍品详情列表
     */
    List<AuctionDetailVO> listByRoom(Long roomId);

    /**
     * 分页查询主播发布的拍品
     *
     * @param merchantId 主播ID
     * @param page       页码（1 起始）
     * @param size       每页大小
     * @return 分页结果
     */
    IPage<AuctionDetailVO> pageMyAuctions(Long merchantId, int page, int size);

    /**
     * 开始竞拍：PENDING -> ACTIVE，初始化 Redis 裁决层并关闭报名
     *
     * @param itemId     拍品ID
     * @param merchantId 主播ID（归属校验）
     */
    void startAuction(Long itemId, Long merchantId);

    /**
     * 用户出价（REST/WS 统一入口）：需已报名；requestId 用于请求幂等
     *
     * @param itemId    拍品ID
     * @param userId    出价用户ID
     * @param amount    出价金额
     * @param requestId 幂等请求号，网络重试复用原值
     * @return 出价结果
     */
    BidResultVO placeBid(Long itemId, Long userId, BigDecimal amount, String requestId);

    /**
     * 结束竞拍（到期自动调用）：有人出价 -> SOLD，无人出价 -> ENDED
     *
     * @param itemId 拍品ID
     */
    void endAuction(Long itemId);

    /**
     * 取消竞拍：释放全部报名保证金并清理 Redis 裁决层状态
     *
     * @param itemId     拍品ID
     * @param merchantId 主播ID（归属校验）
     * @param reason     取消原因
     */
    void cancelAuction(Long itemId, Long merchantId, String reason);
}
