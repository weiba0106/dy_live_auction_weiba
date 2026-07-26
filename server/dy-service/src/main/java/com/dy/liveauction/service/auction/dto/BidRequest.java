package com.dy.liveauction.service.auction.dto;

import lombok.Data;

import java.math.BigDecimal;

@Data
public class BidRequest {
    private BigDecimal amount;
    private String requestId;
}
