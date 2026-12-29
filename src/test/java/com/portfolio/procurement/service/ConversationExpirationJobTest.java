package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.model.AgentConversationStatus;
import com.portfolio.procurement.repository.AgentConversationRepository;
import com.portfolio.procurement.repository.IdempotencyKeyRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ConversationExpirationJobTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-28T20:00:00Z");
    private static final OffsetDateTime FIXED_NOW = FIXED_INSTANT.atOffset(ZoneOffset.UTC);

    @Mock private AgentConversationRepository conversationRepository;
    @Mock private IdempotencyKeyRepository idempotencyKeyRepository;

    private Clock fixedClock;

    @BeforeEach
    void setUp() {
        fixedClock = Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC);
    }

    @Test
    void shouldDoNothingWhenDisabled() {
        ConversationExpirationJob job =
                new ConversationExpirationJob(
                        conversationRepository,
                        idempotencyKeyRepository,
                        fixedClock,
                        false,
                        Duration.ofDays(7),
                        Duration.ofDays(37),
                        100);

        int processed = job.expireAndPurgeConversations();

        assertThat(processed).isZero();
        verify(conversationRepository, never())
                .findExpiredActiveForUpdateSkipLocked(any(), eq(100));
        verify(conversationRepository, never())
                .findPurgeableExpiredForUpdateSkipLocked(any(), eq(100));
        verify(idempotencyKeyRepository, never()).deleteExpiredWithoutOrder(any(), anyInt());
    }

    @Test
    void shouldExpireScrubPayloadsPurgeConversationsAndCleanExpiredNonOrderIdempotencyKeys() {
        ConversationExpirationJob job =
                new ConversationExpirationJob(
                        conversationRepository,
                        idempotencyKeyRepository,
                        fixedClock,
                        true,
                        Duration.ofDays(7),
                        Duration.ofDays(37),
                        50);

        AgentConversation dueActive =
                new AgentConversation(
                        UUID.randomUUID(),
                        "alice",
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        FIXED_NOW.minusMinutes(1),
                        FIXED_NOW.minusDays(31));
        UUID purgeableId1 = UUID.randomUUID();
        UUID purgeableId2 = UUID.randomUUID();
        UUID purgeableId3 = UUID.randomUUID();
        UUID purgeableId4 = UUID.randomUUID();
        UUID purgeableId5 = UUID.randomUUID();
        List<UUID> purgeableIds =
                List.of(purgeableId1, purgeableId2, purgeableId3, purgeableId4, purgeableId5);
        List<AgentConversation> purgeable =
                purgeableIds.stream()
                        .map(
                                id ->
                                        new AgentConversation(
                                                id,
                                                "bob",
                                                "TI",
                                                AgentConversationStatus.EXPIRED,
                                                FIXED_NOW.minusDays(8),
                                                FIXED_NOW.minusDays(38)))
                        .toList();

        when(conversationRepository.findExpiredActiveForUpdateSkipLocked(FIXED_NOW, 50))
                .thenReturn(List.of(dueActive));
        when(conversationRepository.markExpiredByIds(List.of(dueActive.getId()), FIXED_NOW))
                .thenReturn(1);
        when(conversationRepository.findPurgeableExpiredForUpdateSkipLocked(
                        FIXED_NOW.minusDays(7), 50))
                .thenReturn(purgeable);
        when(idempotencyKeyRepository.clearResponsePayloadByConversationIds(purgeableIds))
                .thenReturn(2);
        when(idempotencyKeyRepository.deleteExpiredWithoutOrder(FIXED_NOW.minusDays(37), 50))
                .thenReturn(3);

        int total = job.expireAndPurgeConversations();

        assertThat(total).isEqualTo(6);
        verify(conversationRepository).markExpiredByIds(List.of(dueActive.getId()), FIXED_NOW);
        verify(conversationRepository, never()).saveAllAndFlush(any());

        ArgumentCaptor<OffsetDateTime> cutoffCaptor = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(conversationRepository)
                .findPurgeableExpiredForUpdateSkipLocked(cutoffCaptor.capture(), eq(50));
        assertThat(cutoffCaptor.getValue()).isEqualTo(FIXED_NOW.minusDays(7));

        InOrder order = inOrder(idempotencyKeyRepository, conversationRepository);
        order.verify(idempotencyKeyRepository, times(1))
                .clearResponsePayloadByConversationIds(purgeableIds);
        verify(idempotencyKeyRepository, never()).clearResponsePayloadByConversationId(any());
        order.verify(conversationRepository).deleteAllById(purgeableIds);
        order.verify(idempotencyKeyRepository)
                .deleteExpiredWithoutOrder(FIXED_NOW.minusDays(37), 50);
    }

    @Test
    void shouldCapStage1DrainLoopAtTenBatches() {
        ConversationExpirationJob job =
                new ConversationExpirationJob(
                        conversationRepository,
                        idempotencyKeyRepository,
                        fixedClock,
                        true,
                        Duration.ofDays(7),
                        Duration.ofDays(37),
                        2);

        List<AgentConversation> fullBatch =
                List.of(
                        new AgentConversation(
                                UUID.randomUUID(),
                                "alice",
                                "TI",
                                AgentConversationStatus.ACTIVE,
                                FIXED_NOW.minusMinutes(1),
                                FIXED_NOW.minusDays(31)),
                        new AgentConversation(
                                UUID.randomUUID(),
                                "bob",
                                "TI",
                                AgentConversationStatus.ACTIVE,
                                FIXED_NOW.minusMinutes(2),
                                FIXED_NOW.minusDays(31)));
        List<UUID> fullBatchIds = fullBatch.stream().map(AgentConversation::getId).toList();
        when(conversationRepository.findExpiredActiveForUpdateSkipLocked(FIXED_NOW, 2))
                .thenReturn(fullBatch);
        when(conversationRepository.markExpiredByIds(fullBatchIds, FIXED_NOW)).thenReturn(2);
        when(conversationRepository.findPurgeableExpiredForUpdateSkipLocked(
                        FIXED_NOW.minusDays(7), 2))
                .thenReturn(List.of());
        when(idempotencyKeyRepository.deleteExpiredWithoutOrder(FIXED_NOW.minusDays(37), 2))
                .thenReturn(0);

        int total = job.expireAndPurgeConversations();

        assertThat(total).isEqualTo(20);
        verify(conversationRepository, times(10))
                .findExpiredActiveForUpdateSkipLocked(FIXED_NOW, 2);
        verify(conversationRepository, times(10)).markExpiredByIds(fullBatchIds, FIXED_NOW);
        verify(conversationRepository, never()).saveAllAndFlush(any());
    }
}
