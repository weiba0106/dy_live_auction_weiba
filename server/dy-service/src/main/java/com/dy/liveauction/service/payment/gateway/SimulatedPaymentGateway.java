package com.dy.liveauction.service.payment.gateway;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.dao.entity.PaymentRecord;
import com.dy.liveauction.dao.mapper.PaymentRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * 模拟支付网关 — 演示环境替代真实第三方支付渠道
 *
 * 模拟策略：支付结果由支付记录上的 simulatedResult 字段决定（可手动设置），
 * 缺省 SUCCESS；PROCESSING 用于演示支付中与超时/保护期的竞态处理
 */
@Component
@RequiredArgsConstructor
public class SimulatedPaymentGateway {

    private final PaymentRecordMapper paymentRecordMapper;

    /**
     * 模拟发起支付：直接返回当前记录的模拟结果（无真实渠道调用）
     *
     * @param record 支付记录
     * @return 网关结果
     */
    public GatewayResult pay(PaymentRecord record) {
        return refresh(record);
    }

    /**
     * 查询支付结果：解析记录上的模拟结果，缺省 SUCCESS
     *
     * @param record 支付记录
     * @return 网关结果
     */
    public GatewayResult refresh(PaymentRecord record) {
        return parseResult(record == null ? null : record.getSimulatedResult());
    }

    /**
     * 手动设置模拟结果（CAS 更新失败抛 409，防并发覆盖）
     *
     * @param record 支付记录
     * @param result 目标结果
     */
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

    /**
     * 解析模拟结果字符串（大小写不敏感，空值缺省 SUCCESS，非法值抛 400）
     *
     * @param value 结果字符串
     * @return 网关结果枚举
     */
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

    /** 网关结果：SUCCESS=支付成功；PROCESSING=支付中；FAILED=支付失败 */
    public enum GatewayResult {
        SUCCESS,
        PROCESSING,
        FAILED
    }
}
