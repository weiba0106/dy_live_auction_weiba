package com.dy.liveauction.service.auction.dto;

import lombok.Data;
import java.math.BigDecimal;

/**
 * 拍品创建/修改请求 DTO（创建与修改共用）
 *
 * 字段说明：
 *   - 创建时：startPrice/incrementAmount/durationMinutes 必传，maxPrice/delaySeconds 可选
 *   - 修改时：字段可缺省，缺省保留原值（部分更新语义）
 *   - images 支持单个 URL 或 JSON 数组字符串，服务端统一归一化为数组
 */
@Data
public class AuctionCreateRequest {
    private Long roomId;
    private String name;
    private String description;
    private String images;
    private BigDecimal startPrice;
    private BigDecimal incrementAmount;
    private BigDecimal maxPrice;
    private Integer durationMinutes;
    private Integer delaySeconds;
}
