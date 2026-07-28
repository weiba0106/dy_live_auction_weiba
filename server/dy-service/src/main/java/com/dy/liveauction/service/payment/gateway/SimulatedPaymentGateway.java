package com.dy.liveauction.service.payment.gateway;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.entity.PaymentRecord;
import com.dy.liveauction.dao.mapper.PaymentRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Locale;

@Component
@RequiredArgsConstructor
public class SimulatedPaymentGateway {

    private final PaymentRecordMapper paymentRecordMapper;

    public GatewayResult pay(PaymentRecord record) {
        return refresh(record);
    }

    public GatewayResult refresh(PaymentRecord record) {
        return parseResult(record == null ? null : record.getSimulatedResult());
    }

    public void setResult(PaymentRecord record, GatewayResult result) {
        if (record == null || record.getPayNo() == null || record.getUserId() == null) {
            throw new BizException(404, "Payment record not found");
        }
        if (paymentRecordMapper.updateSimulatedResult(
                record.getPayNo(), record.getOrderId(),
                record.getUserId(), result.name()) != 1) {
            throw new BizException(409, "Payment simulation result was not updated");
        }
        record.setSimulatedResult(result.name());
    }

    public GatewayResult parseResult(String value) {
        String normalized = value == null || value.isBlank()
                ? GatewayResult.SUCCESS.name()
                : value.trim().toUpperCase(Locale.ROOT);
        try {
            return GatewayResult.valueOf(normalized);
        } catch (IllegalArgumentException invalid) {
            throw new BizException(400, "Unsupported payment simulation result");
        }
    }

    public enum GatewayResult {
        SUCCESS,
        PROCESSING,
        FAILED
    }
}
