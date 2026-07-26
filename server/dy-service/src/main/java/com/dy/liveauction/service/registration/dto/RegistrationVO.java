package com.dy.liveauction.service.registration.dto;

import com.dy.liveauction.dao.entity.AuctionRegistration;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
public class RegistrationVO {
    private String registrationNo;
    private Long itemId;
    private Long userId;
    private BigDecimal depositRate;
    private BigDecimal depositAmount;
    private Integer status;
    private LocalDateTime registeredAt;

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
