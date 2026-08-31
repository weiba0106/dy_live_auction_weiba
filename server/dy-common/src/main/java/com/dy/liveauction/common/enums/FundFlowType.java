package com.dy.liveauction.common.enums;

import lombok.Getter;

/**
 * 资金流水类型枚举
 *
 * 覆盖保证金全生命周期动作：
 *   冻结 -> 释放（未中标/取消） / 抵扣尾款（成交支付） / 没收（超时未付）
 * 对应 fund_flows.type 字段，与 biz_no 组合成唯一键保证幂等
 */
@Getter
public enum FundFlowType {
    DEPOSIT_FREEZE(1, "保证金冻结"), DEPOSIT_RELEASE(2, "保证金释放"),
    DEPOSIT_OFFSET(3, "保证金抵扣"), DEPOSIT_FORFEIT(4, "保证金没收"),
    REFUND(5, "退款"), PAYMENT(6, "支付");

    private final int code;
    private final String desc;

    /**
     * 枚举构造
     *
     * @param code 数据库存储的类型码
     * @param desc 类型描述
     */
    FundFlowType(int code, String desc) { this.code = code; this.desc = desc; }

    /**
     * 根据数据库 code 反查枚举，未匹配返回 null
     *
     * @param code 数据库中的类型码
     * @return 对应枚举或 null
     */
    public static FundFlowType fromCode(int code) {
        for (FundFlowType type : values()) if (type.code == code) return type;
        return null;
    }
}
