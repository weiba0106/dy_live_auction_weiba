package com.dy.liveauction.common.enums;

import lombok.Getter;

/**
 * 支付流水状态枚举
 *
 * 流转（对应 payment_records.status 字段）：
 *   INIT(1) -> PROCESSING(2) -> SUCCESS(3) / FAILED(4)
 *   超时关闭：PROCESSING -> CLOSED(5)
 *   迟到成功：CLOSED + 渠道迟到回调 -> SUCCESS_LATE(6) -> REFUNDING(7) -> REFUNDED(8)
 */
@Getter
public enum PaymentStatus {
    INIT(1, "初始化"), PROCESSING(2, "处理中"), SUCCESS(3, "成功"), FAILED(4, "失败"),
    CLOSED(5, "已关闭"), SUCCESS_LATE(6, "延迟成功"), REFUNDING(7, "退款中"), REFUNDED(8, "已退款");

    private final int code;
    private final String desc;

    /**
     * 枚举构造
     *
     * @param code 数据库存储的状态码
     * @param desc 状态描述
     */
    PaymentStatus(int code, String desc) { this.code = code; this.desc = desc; }

    /**
     * 根据数据库 code 反查枚举，未匹配返回 null
     *
     * @param code 数据库中的状态码
     * @return 对应枚举或 null
     */
    public static PaymentStatus fromCode(int code) {
        for (PaymentStatus status : values()) if (status.code == code) return status;
        return null;
    }
}
