package com.dy.liveauction.api.controller;

import com.dy.liveauction.common.result.Result;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.service.auction.AuctionService;
import com.dy.liveauction.service.order.OrderService;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import org.junit.jupiter.api.Test;
import org.redisson.api.RScoredSortedSet;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AuctionUserControllerRankingTest {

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
