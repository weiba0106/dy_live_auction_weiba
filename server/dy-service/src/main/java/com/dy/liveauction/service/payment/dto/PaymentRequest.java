package com.dy.liveauction.service.payment.dto;

import lombok.Data;

@Data
public class PaymentRequest {
    private String mode;

    public static PaymentRequest withMode(String mode) {
        PaymentRequest request = new PaymentRequest();
        request.setMode(mode);
        return request;
    }
}
