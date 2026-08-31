package com.dy.liveauction.api.controller;

import com.dy.liveauction.common.result.Result;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.service.auction.AuctionService;
import com.dy.liveauction.service.auction.dto.AuctionDetailVO;
import com.dy.liveauction.service.order.OrderService;
import com.dy.liveauction.service.payment.PaymentService;
import com.dy.liveauction.service.payment.dto.PaymentResultVO;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class AuctionUserControllerRankingTest {

    @Test
    void optionalAuthenticatedDetailDelegatesToPersonalAuctionView() {
        AuctionService auctions = mock(AuctionService.class);
        AuctionDetailVO personal = new AuctionDetailVO();
        personal.setRegistered(true);
        when(auctions.getDetail(7L, 9L)).thenReturn(personal);
        AuctionUserController controller = new AuctionUserController(
                auctions,
                mock(BidMapper.class),
                mock(OrderService.class),
                mock(PaymentService.class),
                mock(AuctionRegistrationService.class),
                mock(RedissonClient.class));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setAttribute("userId", 9L);

        Result<AuctionDetailVO> result = controller.detail(7L, request);

        assertThat(result.getData().getRegistered()).isTrue();
        verify(auctions).getDetail(7L, 9L);
    }

    @Test
    void authenticatedPaymentRouteDelegatesOnlyToProtectedPaymentService() throws Exception {
        OrderService orders = mock(OrderService.class);
        PaymentService payments = mock(PaymentService.class);
        when(payments.pay(88L, 9L, null)).thenReturn(
                PaymentResultVO.builder()
                        .orderId(88L)
                        .orderStatus(2)
                        .paymentStatus(3)
                        .build());
        AuctionUserController controller = new AuctionUserController(
                mock(AuctionService.class),
                mock(BidMapper.class),
                orders,
                payments,
                mock(AuctionRegistrationService.class),
                mock(RedissonClient.class));

        MockMvcBuilders.standaloneSetup(controller).build()
                .perform(post("/api/order/88/pay")
                        .requestAttr("userId", 9L))
                .andExpect(status().isOk());

        verifyNoInteractions(orders);
        verify(payments).pay(88L, 9L, null);
    }

    @Test
    void rankingReadsCentsWithStringCodecAndReturnsScaleTwoAmount() {
        RedissonClient redissonClient = mock(RedissonClient.class);
        RScoredSortedSet<String> ranking = mock(RScoredSortedSet.class);
        doReturn(ranking).when(redissonClient).getScoredSortedSet(
                "auction:{auction}:7:ranking", StringCodec.INSTANCE);
        when(ranking.valueRangeReversed(0, 19)).thenReturn(List.of("9"));
        when(ranking.getScore("9")).thenReturn(85000D);
        AuctionUserController controller = new AuctionUserController(
                mock(AuctionService.class),
                mock(BidMapper.class),
                mock(OrderService.class),
                mock(PaymentService.class),
                mock(AuctionRegistrationService.class),
                redissonClient);

        Result<List<Map<String, Object>>> result = controller.ranking(7L);

        assertThat(result.getData()).hasSize(1);
        assertThat(result.getData().get(0).get("userId")).isEqualTo(9L);
        BigDecimal amount = (BigDecimal) result.getData().get(0).get("amount");
        assertThat(amount).isEqualByComparingTo("850.00");
        assertThat(amount.scale()).isEqualTo(2);
        verify(redissonClient).getScoredSortedSet(
                "auction:{auction}:7:ranking", StringCodec.INSTANCE);
    }
}
