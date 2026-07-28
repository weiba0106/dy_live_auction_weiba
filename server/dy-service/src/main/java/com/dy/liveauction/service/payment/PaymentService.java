package com.dy.liveauction.service.payment;

import com.dy.liveauction.service.payment.dto.PaymentRequest;
import com.dy.liveauction.service.payment.dto.PaymentResultVO;

import java.time.LocalDateTime;

public interface PaymentService {

    PaymentResultVO pay(Long orderId, Long buyerId, PaymentRequest request);

    PaymentResultVO refresh(Long orderId, Long buyerId);

    void handleDeadline(Long orderId, LocalDateTime now);

    void handleProtectionEnd(Long orderId, LocalDateTime now);

    PaymentResultVO simulateResult(Long orderId, Long buyerId, String result);
}
