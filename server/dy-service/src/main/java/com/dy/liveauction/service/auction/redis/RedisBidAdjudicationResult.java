package com.dy.liveauction.service.auction.redis;

import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Redis出价裁决结果 —— 出价请求处理后的完整响应数据
 *
 * 用途：
 *   adjudicate() 方法的返回类型
 *   包含出价的完整上下文，用于WebSocket广播和服务端处理
 *
 * 字段说明：
 *   - itemId：拍品ID
 *   - roomId：直播间ID
 *   - itemName：拍品名称
 *   - userId：出价用户ID
 *   - amount：出价金额（用户出的价格）
 *   - oldPrice：更新前的价格
 *   - oldBidderId：更新前的出价者
 *   - bidCount：当前总出价次数
 *   - actualEndTime：实际结束时间（可能因延时而延长）
 *   - delayed：是否触发了延时
 *   - sold：是否立即成交（达到封顶价）
 *   - version：当前版本号
 *   - duplicate：是否是重复请求
 *
 * 使用场景：
 *   - WebSocket广播给直播间所有用户
 *   - 通知被超越的用户
 *   - 更新前端拍卖状态
 */
@Data
public class RedisBidAdjudicationResult {
    private Long itemId;
    private Long roomId;
    private String itemName;
    private Long userId;
    private BigDecimal amount;
    private BigDecimal oldPrice;
    private Long oldBidderId;
    private Integer bidCount;
    private LocalDateTime actualEndTime;
    private boolean delayed;
    private boolean sold;
    private Long version;
    private boolean duplicate;
}
