package com.dy.liveauction.service.auction.dto;

import lombok.Data;

import java.math.BigDecimal;

/**
 * 出价请求 DTO（REST/WS 共用）
 *
 * 字段说明：
 *   - amount：出价金额（元，两位小数）
 *   - requestId：幂等请求号，网络重试必须复用原值，
 *     由 Redis requestId 去重表 + DB 唯一键双重保证只生效一次
 */
@Data
public class BidRequest {
    private BigDecimal amount;
    private String requestId;
}
