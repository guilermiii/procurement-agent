package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.model.AgentConversationStatus;
import com.portfolio.procurement.repository.AgentConversationRepository;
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
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ConversationExpirationJobTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-28T20:00:00Z");
    private static final OffsetDateTime FIXED_NOW = FIXED_INSTANT.atOffset(ZoneOffset.UTC);

    @Mock private AgentConversationRepository conversationRepository;

    private Clock fixedClock;

    @BeforeEach
    void setUp() {
        fixedClock = Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC);
    }

    @Test
    void shouldDoNothingWhenDisabled() {
        ConversationExpirationJob job =
                new ConversationExpirationJob(
                        conversationRepository, fixedClock, false, Duration.ofDays(7), 100);

        int processed = job.expireAndPurgeConversations();

        assertThat(processed).isZero();
        verify(conversationRepository, never())
                .findExpiredActiveForUpdateSkipLocked(any(), eq(100));
        verify(conversationRepository, never())
                .findPurgeableExpiredForUpdateSkipLocked(any(), eq(100));
    }

    @Test
    void shouldMarkDueConversationsExpiredAndPurgeOnlyPastGracePeriod() {
        ConversationExpirationJob job =
                new ConversationExpirationJob(
                        conversationRepository, fixedClock, true, Duration.ofDays(7), 50);

        AgentConversation dueActive =
                new AgentConversation(
                        UUID.randomUUID(),
                        "alice",
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        FIXED_NOW.minusMinutes(1),
                        FIXED_NOW.minusDays(31));
        AgentConversation purgeable =
                new AgentConversation(
                        UUID.randomUUID(),
                        "bob",
                        "TI",
                        AgentConversationStatus.EXPIRED,
                        FIXED_NOW.minusDays(8),
                        FIXED_NOW.minusDays(38));

        when(conversationRepository.findExpiredActiveForUpdateSkipLocked(FIXED_NOW, 50))
                .thenReturn(List.of(dueActive));
        when(conversationRepository.findPurgeableExpiredForUpdateSkipLocked(
                        FIXED_NOW.minusDays(7), 50))
                .thenReturn(List.of(purgeable));

        int total = job.expireAndPurgeConversations();

        assertThat(total).isEqualTo(2);
        assertThat(dueActive.getStatus()).isEqualTo(AgentConversationStatus.EXPIRED);
        assertThat(dueActive.getUpdatedAt()).isEqualTo(FIXED_NOW);
        verify(conversationRepository).saveAll(List.of(dueActive));

        ArgumentCaptor<OffsetDateTime> cutoffCaptor = ArgumentCaptor.forClass(OffsetDateTime.class);
        verify(conversationRepository)
                .findPurgeableExpiredForUpdateSkipLocked(cutoffCaptor.capture(), eq(50));
        assertThat(cutoffCaptor.getValue()).isEqualTo(FIXED_NOW.minusDays(7));
        verify(conversationRepository).deleteAll(List.of(purgeable));
    }
}
