package com.dy.liveauction.service.registration;

import com.dy.liveauction.common.exception.BizException;
import com.dy.liveauction.common.exception.ErrorCode;
import com.dy.liveauction.common.enums.RegistrationStatus;
import com.dy.liveauction.dao.entity.AuctionItem;
import com.dy.liveauction.dao.entity.AuctionRegistration;
import com.dy.liveauction.dao.mapper.AuctionItemMapper;
import com.dy.liveauction.dao.mapper.AuctionRegistrationMapper;
import com.dy.liveauction.dao.mapper.FundFlowMapper;
import com.dy.liveauction.dao.mapper.UserMapper;
import com.dy.liveauction.service.auction.redis.RedisBidAdjudicator;
import com.dy.liveauction.service.fund.DepositCalculator;
import com.dy.liveauction.service.registration.dto.RegistrationVO;
import com.dy.liveauction.service.registration.impl.AuctionRegistrationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class AuctionRegistrationServiceImplTest {

    private AuctionItemMapper itemMapper;
    private AuctionRegistrationMapper registrationMapper;
    private FundFlowMapper fundFlowMapper;
    private UserMapper userMapper;
    private RedisBidAdjudicator redisBidAdjudicator;
    private AuctionRegistrationService service;

    @BeforeEach
    void setUp() {
        itemMapper = mock(AuctionItemMapper.class);
        registrationMapper = mock(AuctionRegistrationMapper.class);
        fundFlowMapper = mock(FundFlowMapper.class);
        userMapper = mock(UserMapper.class);
        redisBidAdjudicator = mock(RedisBidAdjudicator.class);
        service = new AuctionRegistrationServiceImpl(itemMapper, registrationMapper, fundFlowMapper,
                userMapper, new DepositCalculator(), redisBidAdjudicator);
    }

    @AfterEach
    void clearTransactionSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void registerFreezesHandCalculatedTenPercentAndReturnsFrozenRegistration() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(pendingItem("800.00"));
        when(registrationMapper.selectByItemAndUser(7L, 9L)).thenReturn(null);
        when(userMapper.freezeDeposit(9L, new BigDecimal("80.00"))).thenReturn(1);

        RegistrationVO result = service.register(7L, 9L);

        assertThat(result.getRegistrationNo()).isEqualTo("REG:7:9");
        assertThat(result.getDepositAmount()).isEqualByComparingTo("80.00");
        assertThat(result.getStatus()).isEqualTo(RegistrationStatus.FROZEN.getCode());
        ArgumentCaptor<com.dy.liveauction.dao.entity.FundFlow> flow = ArgumentCaptor.forClass(com.dy.liveauction.dao.entity.FundFlow.class);
        verify(fundFlowMapper).insert(flow.capture());
        assertThat(flow.getValue().getBizNo()).isEqualTo("DEPOSIT_FREEZE:7:9");
        assertThat(flow.getValue().getAmount()).isEqualByComparingTo("80.00");
    }

    @Test
    void registerReturnsExistingRegistrationWithoutFreezingBalanceAgain() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(pendingItem("800.00"));
        when(registrationMapper.selectByItemAndUser(7L, 9L)).thenReturn(frozenRegistration("80.00"));

        RegistrationVO result = service.register(7L, 9L);

        assertThat(result.getRegistrationNo()).isEqualTo("REG:7:9");
        assertThat(result.getDepositAmount()).isEqualByComparingTo("80.00");
        verify(userMapper, never()).freezeDeposit(anyLong(), any());
        verify(fundFlowMapper, never()).insert(any());
    }

    @Test
    void retryAfterAuctionStartsReturnsExistingRegistrationWithoutFreezingAgain() {
        AuctionItem active = pendingItem("800.00");
        active.setStatus(2);
        AuctionRegistration existing = frozenRegistration("80.00");
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(active);
        when(registrationMapper.selectByItemAndUser(7L, 9L)).thenReturn(existing);

        RegistrationVO result = service.register(7L, 9L);

        assertThat(result.getRegistrationNo()).isEqualTo("REG:7:9");
        assertThat(result.getStatus()).isEqualTo(RegistrationStatus.FROZEN.getCode());
        verify(userMapper, never()).freezeDeposit(anyLong(), any());
        verify(registrationMapper, never()).insert(any());
        verify(fundFlowMapper, never()).insert(any());
    }

    @Test
    void registerRejectsInsufficientBalanceWithoutCreatingRegistration() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(pendingItem("800.00"));
        when(userMapper.freezeDeposit(9L, new BigDecimal("80.00"))).thenReturn(0);

        assertThatThrownBy(() -> service.register(7L, 9L))
                .isInstanceOf(BizException.class)
                .extracting(throwable -> ((BizException) throwable).getCode())
                .isEqualTo(ErrorCode.BALANCE_INSUFFICIENT.getCode());

        verify(registrationMapper, never()).insert(any());
        verify(fundFlowMapper, never()).insert(any());
    }

    @Test
    void registerRejectsAuctionThatIsNoLongerPending() {
        AuctionItem active = pendingItem("800.00");
        active.setStatus(2);
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(active);

        assertThatThrownBy(() -> service.register(7L, 9L)).isInstanceOf(BizException.class);

        verify(userMapper, never()).freezeDeposit(anyLong(), any());
    }

    @Test
    void registerDefersRedisRegistrantSyncUntilAfterCommit() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(pendingItem("800.00"));
        when(userMapper.freezeDeposit(9L, new BigDecimal("80.00"))).thenReturn(1);
        TransactionSynchronizationManager.initSynchronization();

        service.register(7L, 9L);

        verify(redisBidAdjudicator, never()).addRegistrant(anyLong(), anyLong());
        for (TransactionSynchronization synchronization : TransactionSynchronizationManager.getSynchronizations()) {
            synchronization.afterCommit();
        }
        verify(redisBidAdjudicator).addRegistrant(7L, 9L);
    }

    @Test
    void registerWithoutTransactionSynchronizationNeverWritesRedisEarly() {
        when(itemMapper.selectByIdForUpdate(7L)).thenReturn(pendingItem("800.00"));
        when(userMapper.freezeDeposit(9L, new BigDecimal("80.00"))).thenReturn(1);

        RegistrationVO result = service.register(7L, 9L);

        assertThat(result.getRegistrationNo()).isEqualTo("REG:7:9");
        verify(redisBidAdjudicator, never()).addRegistrant(anyLong(), anyLong());
    }

    private AuctionItem pendingItem(String startPrice) {
        AuctionItem item = new AuctionItem();
        item.setId(7L);
        item.setStatus(1);
        item.setStartPrice(new BigDecimal(startPrice));
        item.setDepositRate(new BigDecimal("0.1000"));
        return item;
    }

    private AuctionRegistration frozenRegistration(String amount) {
        AuctionRegistration registration = new AuctionRegistration();
        registration.setRegistrationNo("REG:7:9");
        registration.setItemId(7L);
        registration.setUserId(9L);
        registration.setDepositRate(new BigDecimal("0.1000"));
        registration.setDepositAmount(new BigDecimal(amount));
        registration.setStatus(RegistrationStatus.FROZEN.getCode());
        return registration;
    }
}
