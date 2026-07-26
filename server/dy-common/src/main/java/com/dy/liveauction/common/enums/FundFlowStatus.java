package com.dy.liveauction.common.enums;

import lombok.Getter;

@Getter
public enum FundFlowStatus {
    PROCESSING(1, "处理中"), SUCCESS(2, "成功"), FAILED(3, "失败");

    private final int code;
    private final String desc;

    FundFlowStatus(int code, String desc) { this.code = code; this.desc = desc; }

    public static FundFlowStatus fromCode(int code) {
        for (FundFlowStatus status : values()) if (status.code == code) return status;
        return null;
    }
}
