package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.ConversationDetailResponse;
import com.portfolio.procurement.dto.ConversationMessageResponse;
import com.portfolio.procurement.dto.ConversationSummaryResponse;
import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.model.AgentConversationStatus;
import com.portfolio.procurement.model.AgentMessage;
import com.portfolio.procurement.model.AgentMessageRole;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.repository.AgentConversationRepository;
import com.portfolio.procurement.repository.AgentMessageRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConversationService {

    public static final int DEFAULT_MAX_HISTORY_MESSAGES = 10;
    public static final int DEFAULT_LIST_LIMIT = 20;
    public static final int MAX_LIST_LIMIT = 100;

    private final AgentConversationRepository conversationRepository;
    private final AgentMessageRepository messageRepository;
    private final Clock clock;
    private final Duration conversationTtl;
    private final int maxHistoryMessages;

    public ConversationService(
            AgentConversationRepository conversationRepository,
            AgentMessageRepository messageRepository,
            Clock clock) {
        this(
                conversationRepository,
                messageRepository,
                clock,
                Duration.ofDays(30),
                DEFAULT_MAX_HISTORY_MESSAGES);
    }

    @Autowired
    public ConversationService(
            AgentConversationRepository conversationRepository,
            AgentMessageRepository messageRepository,
            Clock clock,
            @Value("${procurement.conversation.ttl:P30D}") Duration conversationTtl,
            @Value("${procurement.conversation.max-history-messages:10}") int maxHistoryMessages) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.clock = clock;
        this.conversationTtl = conversationTtl != null ? conversationTtl : Duration.ofDays(30);
        this.maxHistoryMessages =
                maxHistoryMessages > 0 ? maxHistoryMessages : DEFAULT_MAX_HISTORY_MESSAGES;
    }

    @Transactional(readOnly = true)
    public List<AgentMessage> loadRecentHistory(UUID conversationId, String ownerSub) {
        if (conversationId == null) {
            return List.of();
        }
        requireOwnedConversation(conversationId, ownerSub);
        List<AgentMessage> desc =
                messageRepository.findByConversationIdOrderByCreatedAtDescIdDesc(
                        conversationId, PageRequest.of(0, maxHistoryMessages));
        if (desc.isEmpty()) {
            return List.of();
        }
        List<AgentMessage> chronological = new ArrayList<>(desc);
        Collections.reverse(chronological);
        return chronological;
    }

    @Transactional
    public UUID recordTurn(
            UUID existingConversationId,
            String ownerSub,
            String department,
            String idempotencyKey,
            String userContent,
            String assistantContent,
            AgentResponseMode responseMode,
            Long purchaseOrderId,
            String structuredPayload,
            int promptTokens,
            int completionTokens,
            BigDecimal estimatedCostUsd) {
        OffsetDateTime now = OffsetDateTime.now(clock);
        String normalizedOwner = ownerSub != null ? ownerSub.trim() : "";
        String normalizedDept =
                department != null && !department.isBlank() ? department.trim() : "TI";

        AgentConversation conversation;
        if (existingConversationId == null) {
            conversation =
                    new AgentConversation(
                            UUID.randomUUID(),
                            normalizedOwner,
                            normalizedDept,
                            AgentConversationStatus.ACTIVE,
                            now.plus(conversationTtl),
                            now);
            conversation = conversationRepository.save(conversation);
        } else {
            conversation = requireOwnedConversation(existingConversationId, normalizedOwner);
            conversation.touch(now);
            conversationRepository.save(conversation);
        }

        UUID conversationId = conversation.getId();
        AgentMessage userMessage =
                new AgentMessage(
                        conversationId,
                        idempotencyKey,
                        AgentMessageRole.USER,
                        userContent != null ? userContent : "",
                        null,
                        null,
                        null,
                        0,
                        0,
                        BigDecimal.ZERO,
                        now);
        AgentMessage assistantMessage =
                new AgentMessage(
                        conversationId,
                        idempotencyKey,
                        AgentMessageRole.ASSISTANT,
                        assistantContent != null ? assistantContent : "",
                        responseMode,
                        purchaseOrderId,
                        structuredPayload,
                        promptTokens,
                        completionTokens,
                        estimatedCostUsd,
                        now);
        messageRepository.save(userMessage);
        messageRepository.save(assistantMessage);
        return conversationId;
    }

    @Transactional(readOnly = true)
    public List<ConversationSummaryResponse> listConversations(String ownerSub, int limit) {
        int safeLimit = clampListLimit(limit);
        return conversationRepository
                .findByOwnerSubNormalizedOrderByUpdatedAtDesc(
                        ownerSub != null ? ownerSub.trim() : "", PageRequest.of(0, safeLimit))
                .stream()
                .map(ConversationSummaryResponse::from)
                .toList();
    }

    @Transactional(readOnly = true)
    public ConversationDetailResponse getConversationDetail(UUID conversationId, String ownerSub) {
        AgentConversation conversation = requireOwnedConversation(conversationId, ownerSub);
        List<ConversationMessageResponse> messages =
                messageRepository
                        .findByConversationIdOrderByCreatedAtAscIdAsc(conversationId)
                        .stream()
                        .map(ConversationMessageResponse::from)
                        .toList();
        return ConversationDetailResponse.from(conversation, messages);
    }

    private AgentConversation requireOwnedConversation(UUID conversationId, String ownerSub) {
        if (conversationId == null || ownerSub == null || ownerSub.isBlank()) {
            throw new ResourceNotFoundException("Conversa nao encontrada");
        }
        return conversationRepository
                .findByIdAndOwnerSubNormalized(conversationId, ownerSub.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Conversa nao encontrada"));
    }

    private static int clampListLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIST_LIMIT;
        }
        return Math.min(limit, MAX_LIST_LIMIT);
    }
}
