package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.ConversationDetailResponse;
import com.portfolio.procurement.dto.ConversationSummaryResponse;
import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.model.AgentConversationStatus;
import com.portfolio.procurement.model.AgentMessage;
import com.portfolio.procurement.model.AgentMessageRole;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.repository.AgentConversationRepository;
import com.portfolio.procurement.repository.AgentMessageRepository;
import com.portfolio.procurement.repository.IdempotencyKeyRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Pageable;

@ExtendWith(MockitoExtension.class)
class ConversationServiceTest {

    private static final Instant FIXED_INSTANT = Instant.parse("2026-12-28T20:00:00Z");
    private static final OffsetDateTime FIXED_NOW = FIXED_INSTANT.atOffset(ZoneOffset.UTC);

    @Mock private AgentConversationRepository conversationRepository;
    @Mock private AgentMessageRepository messageRepository;
    @Mock private IdempotencyKeyRepository idempotencyKeyRepository;

    private ConversationService conversationService;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(FIXED_INSTANT, ZoneOffset.UTC);
        conversationService =
                new ConversationService(
                        conversationRepository,
                        messageRepository,
                        idempotencyKeyRepository,
                        clock,
                        Duration.ofDays(30),
                        2,
                        null);
    }

    @Test
    void shouldCreateNewConversationAndPersistTurnWhenConversationIdIsNull() {
        when(conversationRepository.saveAndFlush(any(AgentConversation.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(messageRepository.saveAndFlush(any(AgentMessage.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        UUID createdId =
                conversationService.recordTurn(
                        null,
                        " alice ",
                        "TI",
                        "key-1",
                        "preciso de monitores",
                        "Encontrei monitor 27 polegadas.",
                        AgentResponseMode.CLARIFICATION,
                        null,
                        "{\"quickReplies\":[]}",
                        100,
                        40,
                        new BigDecimal("0.000120"));

        assertThat(createdId).isNotNull();

        ArgumentCaptor<AgentConversation> convCaptor =
                ArgumentCaptor.forClass(AgentConversation.class);
        verify(conversationRepository).saveAndFlush(convCaptor.capture());
        AgentConversation savedConv = convCaptor.getValue();
        assertThat(savedConv.getOwnerSub()).isEqualTo("alice");
        assertThat(savedConv.getDepartment()).isEqualTo("TI");
        assertThat(savedConv.getStatus()).isEqualTo(AgentConversationStatus.ACTIVE);
        assertThat(savedConv.getExpiresAt()).isEqualTo(FIXED_NOW.plusDays(30));

        ArgumentCaptor<AgentMessage> msgCaptor = ArgumentCaptor.forClass(AgentMessage.class);
        verify(messageRepository, org.mockito.Mockito.times(2)).saveAndFlush(msgCaptor.capture());
        List<AgentMessage> savedMsgs = msgCaptor.getAllValues();
        assertThat(savedMsgs.get(0).getRole()).isEqualTo(AgentMessageRole.USER);
        assertThat(savedMsgs.get(0).getContent()).isEqualTo("preciso de monitores");
        assertThat(savedMsgs.get(0).getStructuredPayload()).isNull();
        assertThat(savedMsgs.get(1).getRole()).isEqualTo(AgentMessageRole.ASSISTANT);
        assertThat(savedMsgs.get(1).getResponseMode()).isEqualTo(AgentResponseMode.CLARIFICATION);
        assertThat(savedMsgs.get(1).getStructuredPayload()).isEqualTo("{\"quickReplies\":[]}");
        assertThat(savedMsgs.get(1).getPromptTokens()).isEqualTo(100);
        assertThat(savedMsgs.get(1).getCompletionTokens()).isEqualTo(40);
    }

    @Test
    void shouldLoadRecentHistoryInChronologicalOrderRespectingSlidingWindow() {
        UUID convId = UUID.randomUUID();
        AgentConversation conv =
                new AgentConversation(
                        convId,
                        "alice",
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        FIXED_NOW.plusDays(30),
                        FIXED_NOW);
        AgentMessage newest =
                new AgentMessage(
                        convId,
                        "k2",
                        AgentMessageRole.ASSISTANT,
                        "resposta 2",
                        AgentResponseMode.CLARIFICATION,
                        null,
                        null,
                        10,
                        5,
                        BigDecimal.ZERO,
                        FIXED_NOW.plusSeconds(10));
        AgentMessage older =
                new AgentMessage(
                        convId,
                        "k2",
                        AgentMessageRole.USER,
                        "pergunta 2",
                        null,
                        null,
                        null,
                        0,
                        0,
                        BigDecimal.ZERO,
                        FIXED_NOW.plusSeconds(5));

        when(conversationRepository.findByIdAndOwnerSubNormalized(convId, "alice"))
                .thenReturn(Optional.of(conv));
        when(messageRepository.findByConversationIdOrderByCreatedAtDescIdDesc(
                        eq(convId), any(Pageable.class)))
                .thenReturn(List.of(newest, older));

        List<AgentMessage> history = conversationService.loadRecentHistory(convId, "alice");

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(messageRepository)
                .findByConversationIdOrderByCreatedAtDescIdDesc(
                        eq(convId), pageableCaptor.capture());
        assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(2);
        assertThat(history).containsExactly(older, newest);
    }

    @Test
    void shouldThrowNotFoundWhenLoadingOrReadingConversationOfAnotherUser() {
        UUID convId = UUID.randomUUID();
        when(conversationRepository.findByIdAndOwnerSubNormalized(convId, "bob"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> conversationService.loadRecentHistory(convId, "bob"))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> conversationService.getConversationDetail(convId, "bob"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void shouldClampListLimitAndReturnConversationSummariesAndDetails() {
        UUID convId = UUID.randomUUID();
        AgentConversation conv =
                new AgentConversation(
                        convId,
                        "alice",
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        FIXED_NOW.plusDays(30),
                        FIXED_NOW);
        AgentMessage msg =
                new AgentMessage(
                        convId,
                        "k1",
                        AgentMessageRole.USER,
                        "oi",
                        null,
                        null,
                        null,
                        0,
                        0,
                        BigDecimal.ZERO,
                        FIXED_NOW);

        when(conversationRepository.findByOwnerSubNormalizedOrderByUpdatedAtDesc(
                        eq("alice"), any(Pageable.class)))
                .thenReturn(List.of(conv));
        when(conversationRepository.findByIdAndOwnerSubNormalized(convId, "alice"))
                .thenReturn(Optional.of(conv));
        when(messageRepository.findByConversationIdOrderByCreatedAtAscIdAsc(convId))
                .thenReturn(List.of(msg));

        List<ConversationSummaryResponse> summaries =
                conversationService.listConversations("alice", 500);
        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(conversationRepository)
                .findByOwnerSubNormalizedOrderByUpdatedAtDesc(
                        eq("alice"), pageableCaptor.capture());
        assertThat(pageableCaptor.getValue().getPageSize())
                .isEqualTo(ConversationService.MAX_LIST_LIMIT);
        assertThat(summaries).hasSize(1);
        assertThat(summaries.getFirst().conversationId()).isEqualTo(convId);

        ConversationDetailResponse detail =
                conversationService.getConversationDetail(convId, "alice");
        assertThat(detail.conversationId()).isEqualTo(convId);
        assertThat(detail.messages()).hasSize(1);
        assertThat(detail.messages().getFirst().content()).isEqualTo("oi");
    }

    @Test
    void shouldRejectDistinctConcurrentTurnLockAndAllowRelease() {
        UUID convId = UUID.randomUUID();

        boolean firstAcquired = conversationService.tryAcquireTurnLock(convId, "key-1");
        assertThat(firstAcquired).isTrue();

        assertThatThrownBy(() -> conversationService.tryAcquireTurnLock(convId, "key-1"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("CONVERSATION_TURN_IN_PROGRESS");

        assertThatThrownBy(() -> conversationService.tryAcquireTurnLock(convId, "key-2"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("CONVERSATION_TURN_IN_PROGRESS");

        conversationService.releaseTurnLock(convId, "key-1");
        assertThat(conversationService.tryAcquireTurnLock(convId, "key-2")).isTrue();
        conversationService.releaseTurnLock(convId, "key-2");
    }

    @Test
    void shouldRejectExpiredConversationWhenLoadingHistoryOrRecordingTurn() {
        UUID convId = UUID.randomUUID();
        AgentConversation expired =
                new AgentConversation(
                        convId,
                        "alice",
                        "TI",
                        AgentConversationStatus.EXPIRED,
                        FIXED_NOW.minusDays(1),
                        FIXED_NOW.minusDays(31));

        when(conversationRepository.findByIdAndOwnerSubNormalized(convId, "alice"))
                .thenReturn(Optional.of(expired));
        when(conversationRepository.findByIdAndOwnerSubNormalizedForUpdate(convId, "alice"))
                .thenReturn(Optional.of(expired));

        assertThatThrownBy(() -> conversationService.loadRecentHistory(convId, "alice"))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("CONVERSATION_EXPIRED");

        assertThatThrownBy(
                        () ->
                                conversationService.recordTurn(
                                        convId,
                                        "alice",
                                        "TI",
                                        "key-exp",
                                        "oi",
                                        "resp",
                                        AgentResponseMode.CLARIFICATION,
                                        null,
                                        null,
                                        0,
                                        0,
                                        BigDecimal.ZERO))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("CONVERSATION_EXPIRED");
    }

    @Test
    void shouldReturnWinningConversationIdOnUniqueMessageCollision() {
        UUID winnerConvId = UUID.randomUUID();
        AgentMessage winnerMsg =
                new AgentMessage(
                        winnerConvId,
                        "key-race",
                        AgentMessageRole.USER,
                        "oi",
                        null,
                        null,
                        null,
                        0,
                        0,
                        BigDecimal.ZERO,
                        FIXED_NOW);

        when(conversationRepository.saveAndFlush(any(AgentConversation.class)))
                .thenAnswer(inv -> inv.getArgument(0));
        when(messageRepository.saveAndFlush(any(AgentMessage.class)))
                .thenThrow(
                        new DataIntegrityViolationException("uk_agent_messages_idempotency_role"));
        when(messageRepository.findFirstByIdempotencyKeyAndRole("key-race", AgentMessageRole.USER))
                .thenReturn(Optional.of(winnerMsg));

        UUID resolved =
                conversationService.recordTurn(
                        null,
                        "alice",
                        "TI",
                        "key-race",
                        "oi",
                        "resp",
                        AgentResponseMode.CLARIFICATION,
                        null,
                        null,
                        0,
                        0,
                        BigDecimal.ZERO);

        assertThat(resolved).isEqualTo(winnerConvId);
    }

    @Test
    void shouldListConversationsWithPaginationAndClampedLimit() {
        when(conversationRepository.findByOwnerSubNormalizedOrderByUpdatedAtDesc(
                        eq("alice"), any(Pageable.class)))
                .thenReturn(List.of());

        conversationService.listConversations("alice", 5, 2);

        ArgumentCaptor<Pageable> pageableCaptor = ArgumentCaptor.forClass(Pageable.class);
        verify(conversationRepository)
                .findByOwnerSubNormalizedOrderByUpdatedAtDesc(
                        eq("alice"), pageableCaptor.capture());
        assertThat(pageableCaptor.getValue().getPageSize()).isEqualTo(5);
        assertThat(pageableCaptor.getValue().getPageNumber()).isEqualTo(2);
    }

    @Test
    void shouldClearIdempotencyPayloadsBeforeDeletingOwnedConversation() {
        UUID convId = UUID.randomUUID();
        AgentConversation conv =
                new AgentConversation(
                        convId,
                        "alice",
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        FIXED_NOW.plusDays(10),
                        FIXED_NOW);
        when(conversationRepository.findByIdAndOwnerSubNormalizedForUpdate(convId, "alice"))
                .thenReturn(Optional.of(conv));
        when(idempotencyKeyRepository.clearResponsePayloadByConversationId(convId)).thenReturn(2);

        conversationService.deleteConversation(convId, " alice ");

        InOrder order = inOrder(idempotencyKeyRepository, conversationRepository);
        order.verify(idempotencyKeyRepository).clearResponsePayloadByConversationId(convId);
        order.verify(conversationRepository).delete(conv);
        order.verify(conversationRepository).flush();
    }

    @Test
    void shouldThrowNotFoundWhenDeletingMissingOrUnownedConversation() {
        UUID convId = UUID.randomUUID();
        when(conversationRepository.findByIdAndOwnerSubNormalizedForUpdate(convId, "bob"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> conversationService.deleteConversation(convId, "bob"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void shouldThrowConflictWhenDeletingConversationWithActiveTurnLock() {
        UUID convId = UUID.randomUUID();
        AgentConversation conv =
                new AgentConversation(
                        convId,
                        "alice",
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        FIXED_NOW.plusDays(10),
                        FIXED_NOW);
        when(conversationRepository.findByIdAndOwnerSubNormalizedForUpdate(convId, "alice"))
                .thenReturn(Optional.of(conv));
        assertThat(conversationService.tryAcquireTurnLock(convId, "key-in-flight")).isTrue();
        try {
            assertThatThrownBy(() -> conversationService.deleteConversation(convId, "alice"))
                    .isInstanceOf(ConflictException.class)
                    .hasMessageContaining(ConversationService.RULE_CONVERSATION_TURN_IN_PROGRESS);
        } finally {
            conversationService.releaseTurnLock(convId, "key-in-flight");
        }
    }

    @Test
    void shouldThrowNotFoundWhenNonOwnerDeletesConversationWithActiveTurnLock() {
        UUID convId = UUID.randomUUID();
        when(conversationRepository.findByIdAndOwnerSubNormalizedForUpdate(convId, "bob"))
                .thenReturn(Optional.empty());
        assertThat(conversationService.tryAcquireTurnLock(convId, "key-in-flight")).isTrue();
        try {
            assertThatThrownBy(() -> conversationService.deleteConversation(convId, "bob"))
                    .isInstanceOf(ResourceNotFoundException.class);
        } finally {
            conversationService.releaseTurnLock(convId, "key-in-flight");
        }
    }

    @Test
    void shouldValidateOwnershipBeforeAcquiringTurnLock() {
        UUID convId = UUID.randomUUID();
        AgentConversation conv =
                new AgentConversation(
                        convId,
                        "alice",
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        FIXED_NOW.plusDays(10),
                        FIXED_NOW);
        when(conversationRepository.findByIdAndOwnerSubNormalized(convId, "alice"))
                .thenReturn(Optional.of(conv));
        when(conversationRepository.findByIdAndOwnerSubNormalized(convId, "bob"))
                .thenReturn(Optional.empty());

        conversationService.validateOwnership(null, "alice");
        conversationService.validateOwnership(convId, "alice");
        assertThatThrownBy(() -> conversationService.validateOwnership(convId, "bob"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void shouldFindLatestAssistantMessageAndBeneficiaryTeamAcrossFullConversation() {
        UUID convId = UUID.randomUUID();
        AgentConversation conv =
                new AgentConversation(
                        convId,
                        "alice",
                        "TI",
                        AgentConversationStatus.ACTIVE,
                        FIXED_NOW.plusDays(10),
                        FIXED_NOW);
        AgentMessage latest =
                new AgentMessage(
                        convId,
                        "k-latest",
                        AgentMessageRole.ASSISTANT,
                        "Revise",
                        AgentResponseMode.CLARIFICATION,
                        null,
                        "{\"ruleTriggered\":\"CONFIRMATION_REQUIRED\"}",
                        0,
                        0,
                        BigDecimal.ZERO,
                        FIXED_NOW);
        when(conversationRepository.findByIdAndOwnerSubNormalized(convId, "alice"))
                .thenReturn(Optional.of(conv));
        when(messageRepository.findFirstByConversationIdAndRoleOrderByCreatedAtDescIdDesc(
                        convId, AgentMessageRole.ASSISTANT))
                .thenReturn(Optional.of(latest));
        when(messageRepository.findLatestBeneficiaryTeamByConversationId(convId))
                .thenReturn(Optional.of("  engenharia\r\n "));

        assertThat(conversationService.findLatestAssistantMessage(convId, "alice"))
                .contains(latest);
        assertThat(conversationService.findLatestBeneficiaryTeam(convId, "alice"))
                .contains("engenharia");
    }
}
