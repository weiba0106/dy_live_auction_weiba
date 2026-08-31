package com.dy.liveauction.service.auction;

import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.User;
import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.BidMapper;
import com.dy.liveauction.dao.mapper.LiveRoomMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auction.dto.AuctionCreateRequest;
import com.dy.liveauction.service.auction.dto.AuctionDetailVO;
import com.dy.liveauction.service.auction.impl.AuctionServiceImpl;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.auction.settlement.AuctionSettlementService;
import com.dy.liveauction.service.auction.settlement.impl.AuctionCancellationPersistenceService;
import com.dy.liveauction.service.auction.ws.AuctionWsBroadcaster;
import com.dy.liveauction.service.cache.CacheService;
import com.dy.liveauction.service.registration.AuctionRegistrationService;
import com.dy.liveauction.service.registration.dto.RegistrationVO;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class AuctionServiceRegistrationRuleTest {

    @Test
    void updateAllowsNumericallyEquivalentFrozenRulesAfterRegistration() {
        AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
        AuctionRegistrationService registrationService = mock(AuctionRegistrationService.class);
        AuctionItem persisted = pendingItem();
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(persisted);
        when(registrationService.count(7L)).thenReturn(1L);

        AuctionServiceImpl service = new AuctionServiceImpl(itemMapper, mock(LiveRoomMapper.class),
                mock(UserMapper.class), mock(BidMapper.class), mock(AuctionWsBroadcaster.class),
                mock(CacheService.class), mock(RedisBidAdjudicator.class),
                mock(ApplicationEventPublisher.class), new AuctionRuleValidator(), registrationService,
                mock(AuctionCancellationPersistenceService.class),
                mock(AuctionSettlementService.class));

        AuctionCreateRequest request = new AuctionCreateRequest();
        request.setName("edited title");
        request.setStartPrice(new BigDecimal("100.0"));
        request.setIncrementAmount(new BigDecimal("10.000"));
        request.setMaxPrice(new BigDecimal("200.0000"));
        request.setDurationMinutes(30);
        request.setDelaySeconds(10);

        assertThatCode(() -> service.updateAuction(7L, 3L, request)).doesNotThrowAnyException();
        InOrder inOrder = inOrder(itemMapper, registrationService);
        inOrder.verify(itemMapper).selectByIdForUpdate(7L);
        inOrder.verify(registrationService).count(7L);
        inOrder.verify(itemMapper).updateById(persisted);
    }

    @Test
    void updateRejectsChangedFrozenRuleWithoutWritingAuction() {
        AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
        AuctionRegistrationService registrationService = mock(AuctionRegistrationService.class);
        AuctionItem persisted = pendingItem();
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(persisted);
        when(registrationService.count(7L)).thenReturn(1L);
        AuctionServiceImpl service = service(itemMapper, registrationService);
        AuctionCreateRequest request = updateRequest();
        request.setStartPrice(new BigDecimal("101.00"));

        assertThatThrownBy(() -> service.updateAuction(7L, 3L, request))
                .isInstanceOf(BizException.class)
                .extracting(throwable -> ((BizException) throwable).getCode())
                .isEqualTo(409);

        verify(itemMapper, never()).updateById(any());
    }

    @Test
    void updateRejectsNonOwnerAfterLockWithoutRuleOrWriteSideEffects() {
        AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
        AuctionRegistrationService registrationService = mock(AuctionRegistrationService.class);
        AuctionItem persisted = pendingItem();
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(persisted);
        AuctionServiceImpl service = service(itemMapper, registrationService);

        assertThatThrownBy(() -> service.updateAuction(7L, 99L, updateRequest()))
                .isInstanceOf(BizException.class)
                .extracting(throwable -> ((BizException) throwable).getCode())
                .isEqualTo(403);

        verifyNoInteractions(registrationService);
        verify(itemMapper, never()).updateById(any());
    }

    @Test
    void userDetailMarksOnlyTheRequestingRegistrantWithoutUsingSharedDetail() {
        AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
        AuctionRegistrationService registrationService = mock(AuctionRegistrationService.class);
        when(itemMapper.selectById(7L)).thenReturn(pendingItem());
        when(registrationService.count(7L)).thenReturn(1L);
        RegistrationVO registration = new RegistrationVO();
        registration.setDepositAmount(new BigDecimal("10.00"));
        registration.setStatus(RegistrationStatus.FROZEN.getCode());
        when(registrationService.get(7L, 9L)).thenReturn(registration);
        AuctionServiceImpl service = service(itemMapper, registrationService);

        AuctionDetailVO registrantDetail = service.getDetail(7L, 9L);
        AuctionDetailVO otherDetail = service.getDetail(7L, 10L);

        assertThat(registrantDetail.getRegistered()).isTrue();
        assertThat(registrantDetail.getRegistrationStatus()).isEqualTo(RegistrationStatus.FROZEN.getCode());
        assertThat(registrantDetail.getDepositAmount()).isEqualByComparingTo("10.00");
        assertThat(otherDetail.getRegistered()).isFalse();
        assertThat(otherDetail.getRegistrationStatus()).isNull();
        assertThat(otherDetail).isNotSameAs(registrantDetail);
        verify(itemMapper, times(2)).selectById(7L);
    }

    @Test
    void merchantDetailExposesSoldWinnerNameAndId() {
        AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
        AuctionRegistrationService registrationService = mock(AuctionRegistrationService.class);
        UserMapper userMapper = mock(UserMapper.class);
        AuctionItem sold = pendingItem();
        sold.setStatus(4);
        sold.setCurrentBidderId(9L);
        sold.setWinnerId(9L);
        when(itemMapper.selectById(7L)).thenReturn(sold);
        User winner = new User();
        winner.setId(9L);
        winner.setNickname("竞拍赢家");
        when(userMapper.selectById(9L)).thenReturn(winner);

        AuctionDetailVO detail = service(itemMapper, registrationService, userMapper)
                .getMerchantDetail(7L, 3L);

        assertThat(detail.getCurrentBidderId()).isEqualTo(9L);
        assertThat(detail.getCurrentBidderName()).isEqualTo("竞拍赢家");
        assertThat(detail.getWinnerId()).isEqualTo(9L);
        assertThat(detail.getWinnerName()).isEqualTo("竞拍赢家");
        verify(userMapper).selectById(9L);
    }

    @Test
    void merchantDetailFallsBackToBidderIdForLegacySoldAuction() {
        AuctionItemMapper itemMapper = mock(AuctionItemMapper.class);
        AuctionRegistrationService registrationService = mock(AuctionRegistrationService.class);
        UserMapper userMapper = mock(UserMapper.class);
        AuctionItem sold = pendingItem();
        sold.setStatus(4);
        sold.setCurrentBidderId(11L);
        when(itemMapper.selectById(7L)).thenReturn(sold);

        AuctionDetailVO detail = service(itemMapper, registrationService, userMapper)
                .getMerchantDetail(7L, 3L);

        assertThat(detail.getWinnerId()).isEqualTo(11L);
        assertThat(detail.getWinnerName()).isEqualTo("用户 #11");
    }

    private AuctionServiceImpl service(AuctionItemMapper itemMapper, AuctionRegistrationService registrationService) {
        return service(itemMapper, registrationService, mock(UserMapper.class));
    }

    private AuctionServiceImpl service(AuctionItemMapper itemMapper,
                                       AuctionRegistrationService registrationService,
                                       UserMapper userMapper) {
        return new AuctionServiceImpl(itemMapper, mock(LiveRoomMapper.class),
                userMapper, mock(BidMapper.class), mock(AuctionWsBroadcaster.class),
                mock(CacheService.class), mock(RedisBidAdjudicator.class),
                mock(ApplicationEventPublisher.class), new AuctionRuleValidator(), registrationService,
                mock(AuctionCancellationPersistenceService.class),
                mock(AuctionSettlementService.class));
    }

    private AuctionCreateRequest updateRequest() {
        AuctionCreateRequest request = new AuctionCreateRequest();
        request.setName("edited title");
        request.setStartPrice(new BigDecimal("100.0"));
        request.setIncrementAmount(new BigDecimal("10.000"));
        request.setMaxPrice(new BigDecimal("200.0000"));
        request.setDurationMinutes(30);
        request.setDelaySeconds(10);
        return request;
    }

    private AuctionItem pendingItem() {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setRoomId(5L);
        item.setMerchantId(3L);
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
