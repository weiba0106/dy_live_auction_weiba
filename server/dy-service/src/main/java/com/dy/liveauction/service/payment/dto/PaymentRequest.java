package com.dy.liveauction.service.payment.dto;

import lombok.Data;

/**
 * 支付请求 DTO — mode 选择模拟网关的结果分支（SUCCESS/PROCESSING/FAILED）
 */
@Data
public class PaymentRequest {
    private String mode;

    /**
     * 快捷构造指定模式的请求
     *
     * @param mode 模拟模式
     * @return 请求对象
     */
    public static PaymentRequest withMode(String mode) {
        PaymentRequest request = new PaymentRequest();
        request.setMode(mode);
        return request;
    }
}
