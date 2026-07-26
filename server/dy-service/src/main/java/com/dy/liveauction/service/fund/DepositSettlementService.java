package com.dy.liveauction.service.fund;

public interface DepositSettlementService {

    void release(Long itemId, Long userId, String reason);

    void releaseAll(Long itemId, String reason);

    void releaseLosers(Long itemId, Long winnerId, String reason);

    void offsetWinner(Long orderId);

    void forfeitWinner(Long orderId);
}
