package com.dy.liveauction.common.enums;

import lombok.Getter;

@Getter
public enum PaymentStatus {
    INIT(1, "初始化"), PROCESSING(2, "处理中"), SUCCESS(3, "成功"), FAILED(4, "失败"),
    CLOSED(5, "已关闭"), SUCCESS_LATE(6, "延迟成功"), REFUNDING(7, "退款中"), REFUNDED(8, "已退款");

    private final int code;
    private final String desc;

    PaymentStatus(int code, String desc) { this.code = code; this.desc = desc; }

    public static PaymentStatus fromCode(int code) {
        for (PaymentStatus status : values()) if (status.code == code) return status;
        return null;
    }
}
