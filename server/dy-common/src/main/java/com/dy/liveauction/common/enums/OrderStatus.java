package com.dy.liveauction.common.enums;

import lombok.Getter;

@Getter
public enum OrderStatus {

    WAIT_PAY(1, "待付款"),
    PAID(2, "已付款"),
    CLOSED(3, "已关闭"),
    PAYING(4, "支付中"),
    PAY_CONFIRMING(5, "支付确认中"),
    CLOSE_PENDING(6, "关闭处理中"),
    REFUNDING(7, "退款中"),
    REFUNDED(8, "已退款");

    private final int code;
    private final String desc;

    OrderStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    public static OrderStatus fromCode(int code) {
        for (OrderStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        return null;
    }
}
