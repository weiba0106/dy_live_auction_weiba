package com.dy.liveauction.common.enums;

import lombok.Getter;

/**
 * 报名/保证金状态枚举
 *
 * 流转（对应 auction_registrations.deposit_status 字段）：
 *   报名冻结：FROZEN(1)
 *   未中标/拍品取消：FROZEN -> RELEASED(2)
 *   中标支付成功：FROZEN -> OFFSET(3)（抵扣尾款）
 *   中标超时未付：FROZEN -> FORFEITED(4)（罚没）
 *   特殊争议场景：FROZEN -> REFUNDING(5) -> REFUNDED(6)
 */
@Getter
public enum RegistrationStatus {
    FROZEN(1, "已冻结"), RELEASED(2, "已释放"), OFFSET(3, "已抵扣"),
    FORFEITED(4, "已没收"), REFUNDING(5, "退款中"), REFUNDED(6, "已退款");

    private final int code;
    private final String desc;

    /**
     * 枚举构造
     *
     * @param code 数据库存储的状态码
     * @param desc 状态描述
     */
    RegistrationStatus(int code, String desc) { this.code = code; this.desc = desc; }

    /**
     * 根据数据库 code 反查枚举，未匹配返回 null
     *
     * @param code 数据库中的状态码
     * @return 对应枚举或 null
     */
    public static RegistrationStatus fromCode(int code) {
        for (RegistrationStatus status : values()) if (status.code == code) return status;
        return null;
    }
}
