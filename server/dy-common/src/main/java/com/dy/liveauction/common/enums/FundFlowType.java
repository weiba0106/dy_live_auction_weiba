package com.dy.liveauction.common.enums;

import lombok.Getter;

@Getter
public enum FundFlowType {
    DEPOSIT_FREEZE(1, "保证金冻结"), DEPOSIT_RELEASE(2, "保证金释放"),
    DEPOSIT_OFFSET(3, "保证金抵扣"), DEPOSIT_FORFEIT(4, "保证金没收"),
    REFUND(5, "退款"), PAYMENT(6, "支付");

    private final int code;
    private final String desc;

    FundFlowType(int code, String desc) { this.code = code; this.desc = desc; }

    public static FundFlowType fromCode(int code) {
        for (FundFlowType type : values()) if (type.code == code) return type;
        return null;
    }
}
