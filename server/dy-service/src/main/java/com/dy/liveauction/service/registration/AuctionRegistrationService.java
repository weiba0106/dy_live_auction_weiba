package com.dy.liveauction.service.registration;

import com.dy.liveauction.service.registration.dto.RegistrationVO;

import java.math.BigDecimal;
import java.util.List;

public interface AuctionRegistrationService {
    RegistrationVO register(Long itemId, Long userId);
    RegistrationVO get(Long itemId, Long userId);
    List<RegistrationVO> listByUser(Long userId);
    List<Long> listFrozenUserIds(Long itemId);
    long count(Long itemId);
    BigDecimal sumFrozen(Long itemId);
}
