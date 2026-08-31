package com.dy.liveauction.service.registration.dto;

import com.dy.liveauction.dao.entity.AuctionRegistration;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 报名记录视图对象 — 对外返回的竞拍报名信息
 * 包含报名编号、保证金比例/金额、报名状态与报名时间
 */
@Data
public class RegistrationVO {
    private String registrationNo;
    private Long itemId;
    private Long userId;
    private BigDecimal depositRate;
    private BigDecimal depositAmount;
    private Integer status;
    private LocalDateTime registeredAt;

    /**
     * 从报名实体转换为视图对象
     *
     * @param registration 报名实体
     * @return 报名视图对象
     */
    public static RegistrationVO from(AuctionRegistration registration) {
        RegistrationVO vo = new RegistrationVO();
        vo.setRegistrationNo(registration.getRegistrationNo());
        vo.setItemId(registration.getItemId());
        vo.setUserId(registration.getUserId());
        vo.setDepositRate(registration.getDepositRate());
        vo.setDepositAmount(registration.getDepositAmount());
        vo.setStatus(registration.getStatus());
        vo.setRegisteredAt(registration.getRegisteredAt());
        return vo;
    }
}
