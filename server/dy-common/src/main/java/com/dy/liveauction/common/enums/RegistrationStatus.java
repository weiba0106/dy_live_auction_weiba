package com.dy.liveauction.common.enums;

import lombok.Getter;

@Getter
public enum RegistrationStatus {
    FROZEN(1, "已冻结"), RELEASED(2, "已释放"), OFFSET(3, "已抵扣"),
    FORFEITED(4, "已没收"), REFUNDING(5, "退款中"), REFUNDED(6, "已退款");

    private final int code;
    private final String desc;

    RegistrationStatus(int code, String desc) { this.code = code; this.desc = desc; }

    public static RegistrationStatus fromCode(int code) {
        for (RegistrationStatus status : values()) if (status.code == code) return status;
        return null;
    }
}
