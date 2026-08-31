package com.dy.liveauction.service.auction.mq;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RedisBidOutboxTest {

    private final RedissonClient redisson = mock(RedissonClient.class);
    private final RScript script = mock(RScript.class);
    private RedisBidOutbox outbox;

    @BeforeEach
    void setUp() {
        when(redisson.getScript(StringCodec.INSTANCE)).thenReturn(script);
        outbox = new RedisBidOutbox(redisson);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void claimReturnsPayloadWithTheLeaseTokenThatMustGuardLaterMutation() {
        doReturn(List.of("7:req-1", "{\"eventId\":\"7:req-1\"}"))
                .when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                        eq(RScript.ReturnType.MULTI), anyList(),
                        eq("1000"), eq("31000"), eq("10"), eq("owner-1"));

        List<RedisBidOutbox.OutboxEntry> entries =
                outbox.claim(1_000L, 30_000L, 10, "owner-1");

        assertThat(entries).containsExactly(new RedisBidOutbox.OutboxEntry(
                "7:req-1", "{\"eventId\":\"7:req-1\"}", "owner-1"));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void confirmDeletesOnlyTheEntryStillOwnedByTheExpectedLease() {
        doReturn(1L).when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                eq(RScript.ReturnType.INTEGER), anyList(), eq("7:req-1"), eq("owner-1"));

        assertThat(outbox.confirm("7:req-1", "owner-1")).isTrue();
        verify(script).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                eq(RScript.ReturnType.INTEGER), anyList(), eq("7:req-1"), eq("owner-1"));
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void failedPublishReleasesTheOwnedEntryBackToPendingAtTheRequestedTime() {
        doReturn(1L).when(script).eval(eq(RScript.Mode.READ_WRITE), anyString(),
                eq(RScript.ReturnType.INTEGER), anyList(),
                eq("7:req-1"), eq("owner-1"), eq("6000"));

        assertThat(outbox.release("7:req-1", "owner-1", 6_000L)).isTrue();
    }
}
