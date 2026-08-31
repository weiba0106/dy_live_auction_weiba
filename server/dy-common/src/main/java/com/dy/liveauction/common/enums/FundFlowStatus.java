package com.dy.liveauction.common.enums;

import lombok.Getter;

/**
 * 资金流水状态枚举
 *
 * 流转：PROCESSING(1) -> SUCCESS(2) / FAILED(3)，终态不可逆
 * 对应 fund_flows.status 字段
 */
@Getter
public enum FundFlowStatus {
    PROCESSING(1, "处理中"), SUCCESS(2, "成功"), FAILED(3, "失败");

    private final int code;
    private final String desc;

    /**
     * 枚举构造
     *
     * @param code 数据库存储的状态码
     * @param desc 状态描述
     */
    FundFlowStatus(int code, String desc) { this.code = code; this.desc = desc; }

    /**
     * 根据数据库 code 反查枚举，未匹配返回 null
     *
     * @param code 数据库中的状态码
     * @return 对应枚举或 null
     */
    public static FundFlowStatus fromCode(int code) {
        for (FundFlowStatus status : values()) if (status.code == code) return status;
        return null;
    }
}
