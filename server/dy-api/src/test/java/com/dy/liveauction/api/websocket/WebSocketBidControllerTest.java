package com.dy.liveauction.api.websocket;

import com.dy.liveauction.service.auction.AuctionService;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.security.Principal;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class WebSocketBidControllerTest {

    @Test
    void authenticatedPrincipalIdentityIsUsedForBidDelegation() {
        AuctionService auctions = mock(AuctionService.class);
        WebSocketBidController controller = new WebSocketBidController(auctions);
        Principal principal = () -> "9";

        controller.handleBid(Map.of(
                "itemId", 7,
                "amount", "850.25",
                "requestId", "request-1"), principal);

        verify(auctions).placeBid(
                7L, 9L, new BigDecimal("850.25"), "request-1");
    }
}
