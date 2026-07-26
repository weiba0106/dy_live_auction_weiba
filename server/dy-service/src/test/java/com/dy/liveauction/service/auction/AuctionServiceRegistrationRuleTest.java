package com.dy.liveauction.service.auction;

import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.dao.mapper.LiveRoomMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auction.dto.AuctionCreateRequest;
import com.dy.liveauction.service.auction.impl.AuctionServiceImpl;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.ws.AuctionWsBroadcaster;
import com.dy.liveauction.service.cache.CacheService;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

class AuctionServiceRegistrationRuleTest {

    @Test
    void updateAllowsNumericallyEquivalentFrozenRulesAfterRegistration() {
        AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
        AuctionRegistrationService registrationService = mock(AuctionRegistrationService.class);
        AuctionItem persisted = pendingItem();
        when(itemMapper.selectById(7L)).thenReturn(persisted);
        when(registrationService.count(7L)).thenReturn(1L);

        AuctionServiceImpl service = new AuctionServiceImpl(itemMapper, mock(LiveRoomMapper.class),
                mock(UserMapper.class), mock(BidMapper.class), mock(AuctionWsBroadcaster.class),
                mock(RedissonClient.class), mock(CacheService.class), mock(RedisBidAdjudicator.class),
                mock(ApplicationEventPublisher.class), new AuctionRuleValidator(), registrationService);

        AuctionCreateRequest request = new AuctionCreateRequest();
        request.setName("edited title");
        request.setStartPrice(new BigDecimal("100.0"));
        request.setIncrementAmount(new BigDecimal("10.000"));
        request.setMaxPrice(new BigDecimal("200.0000"));
        request.setDurationMinutes(30);
        request.setDelaySeconds(10);

        assertThatCode(() -> service.updateAuction(7L, request)).doesNotThrowAnyException();
        verify(itemMapper).updateById(persisted);
    }

    private AuctionItem pendingItem() {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setRoomId(5L);
        item.setStatus(1);
        item.setName("original title");
        item.setStartPrice(new BigDecimal("100.00"));
        item.setIncrementAmount(new BigDecimal("10.00"));
        item.setMaxPrice(new BigDecimal("200.00"));
        item.setDurationMinutes(30);
        item.setDelaySeconds(10);
        return item;
    }
}
