package com.dy.liveauction.common.enums;

import lombok.Getter;

/**
 * 订单状态枚举
 *
 * 支付临界态设计（对应 orders.status 字段）：
 *   WAIT_PAY(1) -> PAYING(4) -> PAID(2)
 *   超时路径：WAIT_PAY -> CLOSED(3)；
 *   临界保护：PAYING -> PAY_CONFIRMING(5)/CLOSE_PENDING(6) -> PAID/CLOSED
 *   迟到支付：CLOSED + 渠道迟到成功 -> REFUNDING(7) -> REFUNDED(8)
 * 状态变更一律通过 CAS（UPDATE ... WHERE status IN (...)）抢状态，见 PaymentServiceImpl
 */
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

    /**
     * 枚举构造
     *
     * @param code 数据库存储的状态码
     * @param desc 用户可见的状态描述
     */
    OrderStatus(int code, String desc) {
        this.code = code;
        this.desc = desc;
    }

    /**
     * 根据数据库 code 反查枚举，未匹配返回 null
     *
     * @param code 数据库中的状态码
     * @return 对应枚举或 null
     */
    public static OrderStatus fromCode(int code) {
        for (OrderStatus status : values()) {
            if (status.code == code) {
                return status;
            }
        }
        return null;
    }
}
