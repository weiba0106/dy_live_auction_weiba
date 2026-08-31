package com.dy.liveauction.service.payment;

import com.dy.liveauction.service.payment.dto.PaymentRequest;
import com.dy.liveauction.service.payment.dto.PaymentResultVO;

import java.time.LocalDateTime;

/**
 * 支付服务接口 — 订单支付全流程（发起/轮询/超时/保护期判定）
 *
 * 核心状态模型：订单状态（WAIT_PAY→PAY_CONFIRMING→PAID/CLOSED）
 * 与支付记录状态（PENDING→SUCCESS/FAILED/CLOSED）双轨推进，
 * 超时关单与支付回调通过 CAS + 保护期解决竞态
 */
public interface PaymentService {

    /**
     * 发起支付（幂等：已有进行中支付记录则复用）
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID（归属校验）
     * @param request 支付请求（模拟模式选择）
     * @return 支付结果视图
     */
    PaymentResultVO pay(Long orderId, Long buyerId, PaymentRequest request);

    /**
     * 轮询支付结果（前端轮询入口，推动支付中→成功/失败的最终判定）
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID
     * @return 支付结果视图
     */
    PaymentResultVO refresh(Long orderId, Long buyerId);

    /**
     * 支付截止处理：截止时支付成功→进入保护期等待确认；
     * 否则 CAS 关单并没收保证金
     *
     * @param orderId 订单ID
     * @param now     当前时间
     */
    void handleDeadline(Long orderId, LocalDateTime now);

    /**
     * 保护期结束判定：支付成功→确认完成（抵扣保证金）；否则关单违约处理
     *
     * @param orderId 订单ID
     * @param now     当前时间
     */
    void handleProtectionEnd(Long orderId, LocalDateTime now);

    /**
     * 模拟支付网关结果（演示环境手动设置 SUCCESS/PROCESSING/FAILED）
     *
     * @param orderId 订单ID
     * @param buyerId 买家用户ID
     * @param result  模拟结果字符串
     * @return 支付结果视图
     */
    PaymentResultVO simulateResult(Long orderId, Long buyerId, String result);
}
