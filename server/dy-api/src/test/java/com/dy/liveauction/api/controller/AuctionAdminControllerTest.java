package com.dy.liveauction.api.controller;

import com.dy.liveauction.dao.mapper.OrderMapper;
import com.dy.liveauction.service.auction.AuctionService;
import com.dy.liveauction.service.auction.dto.AuctionCreateRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AuctionAdminControllerTest {

    @Test
    void everySingleAuctionMutationAndDetailDelegatesMerchantIdentity() {
        AuctionService auctions = mock(AuctionService.class);
        AuctionAdminController controller =
                new AuctionAdminController(auctions, mock(OrderMapper.class));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("userId", 3L);
        AuctionCreateRequest update = new AuctionCreateRequest();

        controller.update(7L, update, request);
        controller.detail(7L, request);
        controller.start(7L, request);
        controller.cancel(7L, "merchant cancelled", request);

        verify(auctions).updateAuction(7L, 3L, update);
        verify(auctions).getMerchantDetail(7L, 3L);
        verify(auctions).startAuction(7L, 3L);
        verify(auctions).cancelAuction(7L, 3L, "merchant cancelled");
    }
}
