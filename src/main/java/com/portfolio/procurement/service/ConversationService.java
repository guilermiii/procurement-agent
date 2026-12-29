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
import com.portfolio.procurement.repository.IdempotencyKeyRepository;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@BusinessRule(
        id = "RN-23",
        title = "Conversa multi-turn, Anti-IDOR e lock por turno",
        phase = "AGENT_BOUNDARY",
        summary =
                "Valida ownership (404 antes do lock), impede turnos simultaneos na mesma conversa (409) e expira apos TTL.",
        codes = {RuleCode.CONVERSATION_EXPIRED, RuleCode.CONVERSATION_TURN_IN_PROGRESS})
public class ConversationService {

    public static final int DEFAULT_MAX_HISTORY_MESSAGES = 10;
    public static final int DEFAULT_LIST_LIMIT = 20;
    public static final int MAX_LIST_LIMIT = 100;
    public static final String RULE_CONVERSATION_EXPIRED = RuleCode.CONVERSATION_EXPIRED.code();
    public static final String RULE_CONVERSATION_TURN_IN_PROGRESS =
            RuleCode.CONVERSATION_TURN_IN_PROGRESS.code();

    private static final Logger log = LoggerFactory.getLogger(ConversationService.class);

    private final AgentConversationRepository conversationRepository;
    private final AgentMessageRepository messageRepository;
    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final Clock clock;
    private final Duration conversationTtl;
    private final int maxHistoryMessages;
    private final TransactionTemplate writeTxTemplate;
    private final TransactionTemplate readTxTemplate;
    private final ConcurrentMap<UUID, String> activeTurnLocks = new ConcurrentHashMap<>();

    public ConversationService(
            AgentConversationRepository conversationRepository,
            AgentMessageRepository messageRepository,
            Clock clock) {
        this(
                conversationRepository,
                messageRepository,
                null,
                clock,
                Duration.ofDays(30),
                DEFAULT_MAX_HISTORY_MESSAGES,
                null);
    }

    public ConversationService(
            AgentConversationRepository conversationRepository,
            AgentMessageRepository messageRepository,
            Clock clock,
            Duration conversationTtl,
            int maxHistoryMessages) {
        this(
                conversationRepository,
                messageRepository,
                null,
                clock,
                conversationTtl,
                maxHistoryMessages,
                null);
    }

    @Autowired
    public ConversationService(
            AgentConversationRepository conversationRepository,
            AgentMessageRepository messageRepository,
            IdempotencyKeyRepository idempotencyKeyRepository,
            Clock clock,
            @Value("${procurement.conversation.ttl:P30D}") Duration conversationTtl,
            @Value("${procurement.conversation.max-history-messages:10}") int maxHistoryMessages,
            PlatformTransactionManager transactionManager) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.clock = clock;
        this.conversationTtl = conversationTtl != null ? conversationTtl : Duration.ofDays(30);
        this.maxHistoryMessages =
                maxHistoryMessages > 0 ? maxHistoryMessages : DEFAULT_MAX_HISTORY_MESSAGES;
        if (transactionManager != null) {
            TransactionTemplate write = new TransactionTemplate(transactionManager);
            write.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            this.writeTxTemplate = write;

            TransactionTemplate read = new TransactionTemplate(transactionManager);
            read.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            read.setReadOnly(true);
            this.readTxTemplate = read;
        } else {
            this.writeTxTemplate = null;
            this.readTxTemplate = null;
        }
    }

    @Transactional(readOnly = true)
    public void validateOwnership(UUID conversationId, String ownerSub) {
        if (conversationId == null) {
            return;
        }
        requireOwnedConversation(conversationId, ownerSub);
    }

    public boolean tryAcquireTurnLock(UUID conversationId, String idempotencyKey) {
        if (conversationId == null || idempotencyKey == null || idempotencyKey.isBlank()) {
            return false;
        }
        String existing = activeTurnLocks.putIfAbsent(conversationId, idempotencyKey);
        if (existing == null) {
            return true;
        }
        throw new ConflictException(
                "Ja existe um turno em andamento para esta conversa ("
                        + RULE_CONVERSATION_TURN_IN_PROGRESS
                        + ")",
                RULE_CONVERSATION_TURN_IN_PROGRESS);
    }

    public void releaseTurnLock(UUID conversationId, String idempotencyKey) {
        if (conversationId == null || idempotencyKey == null) {
            return;
        }
        activeTurnLocks.remove(conversationId, idempotencyKey);
    }

    @Transactional(readOnly = true)
    public List<AgentMessage> loadRecentHistory(UUID conversationId, String ownerSub) {
        if (conversationId == null) {
            return List.of();
        }
        AgentConversation conversation = requireOwnedConversation(conversationId, ownerSub);
        ensureNotExpired(conversation, OffsetDateTime.now(clock));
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

    @Transactional(readOnly = true)
    public Optional<AgentMessage> findLatestAssistantMessage(UUID conversationId, String ownerSub) {
        if (conversationId == null) {
            return Optional.empty();
        }
        AgentConversation conversation = requireOwnedConversation(conversationId, ownerSub);
        ensureNotExpired(conversation, OffsetDateTime.now(clock));
        return messageRepository.findFirstByConversationIdAndRoleOrderByCreatedAtDescIdDesc(
                conversationId, AgentMessageRole.ASSISTANT);
    }

    @Transactional(readOnly = true)
    public Optional<String> findLatestBeneficiaryTeam(UUID conversationId, String ownerSub) {
        if (conversationId == null) {
            return Optional.empty();
        }
        AgentConversation conversation = requireOwnedConversation(conversationId, ownerSub);
        ensureNotExpired(conversation, OffsetDateTime.now(clock));
        return messageRepository
                .findLatestBeneficiaryTeamByConversationId(conversationId)
                .map(DepartmentScopeGuard::sanitizeBeneficiaryTeam)
                .filter(team -> team != null && !team.isBlank());
    }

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
        try {
            return executeWrite(
                    () ->
                            persistTurnInTransaction(
                                    existingConversationId,
                                    ownerSub,
                                    department,
                                    idempotencyKey,
                                    userContent,
                                    assistantContent,
                                    responseMode,
                                    purchaseOrderId,
                                    structuredPayload,
                                    promptTokens,
                                    completionTokens,
                                    estimatedCostUsd));
        } catch (DataIntegrityViolationException e) {
            Optional<UUID> existing = findConversationIdByIdempotencyKey(idempotencyKey);
            if (existing.isPresent()) {
                log.info(
                        "Concurrent duplicate turn resolved without 25P02 idempotencyKey={} conversationId={}",
                        sanitizeForLog(idempotencyKey),
                        existing.get());
                return existing.get();
            }
            throw e;
        }
    }

    private UUID persistTurnInTransaction(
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
            conversation = conversationRepository.saveAndFlush(conversation);
        } else {
            conversation =
                    requireOwnedConversationForUpdate(existingConversationId, normalizedOwner);
            ensureNotExpired(conversation, now);
            conversation.touch(now);
            conversationRepository.saveAndFlush(conversation);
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
        messageRepository.saveAndFlush(userMessage);
        messageRepository.saveAndFlush(assistantMessage);
        return conversationId;
    }

    private Optional<UUID> findConversationIdByIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return Optional.empty();
        }
        return executeRead(
                () ->
                        messageRepository
                                .findFirstByIdempotencyKeyAndRole(
                                        idempotencyKey, AgentMessageRole.USER)
                                .map(AgentMessage::getConversationId));
    }

    private <T> T executeWrite(java.util.function.Supplier<T> action) {
        if (writeTxTemplate == null) {
            return action.get();
        }
        return writeTxTemplate.execute(status -> action.get());
    }

    private <T> T executeRead(java.util.function.Supplier<T> action) {
        if (readTxTemplate == null) {
            return action.get();
        }
        return readTxTemplate.execute(status -> action.get());
    }

    private static void ensureNotExpired(AgentConversation conversation, OffsetDateTime now) {
        if (conversation.getStatus() == AgentConversationStatus.EXPIRED
                || !conversation.getExpiresAt().isAfter(now)) {
            throw new ConflictException(
                    "Conversa expirada (" + RULE_CONVERSATION_EXPIRED + ")",
                    RULE_CONVERSATION_EXPIRED);
        }
    }

    private static String sanitizeForLog(String value) {
        return value == null ? "null" : value.replace('\r', '_').replace('\n', '_');
    }

    @Transactional(readOnly = true)
    public List<ConversationSummaryResponse> listConversations(String ownerSub, int limit) {
        return listConversations(ownerSub, limit, 0);
    }

    @Transactional(readOnly = true)
    public List<ConversationSummaryResponse> listConversations(
            String ownerSub, int limit, int page) {
        int safeLimit = clampListLimit(limit);
        int safePage = Math.max(page, 0);
        return conversationRepository
                .findByOwnerSubNormalizedOrderByUpdatedAtDesc(
                        ownerSub != null ? ownerSub.trim() : "",
                        PageRequest.of(safePage, safeLimit))
                .stream()
                .map(ConversationSummaryResponse::from)
                .toList();
    }

    @Transactional
    public void deleteConversation(UUID conversationId, String ownerSub) {
        AgentConversation conversation =
                requireOwnedConversationForUpdate(conversationId, ownerSub);
        String deleteToken = "DELETE:" + UUID.randomUUID();
        String existingLock = activeTurnLocks.putIfAbsent(conversationId, deleteToken);
        if (existingLock != null) {
            throw new ConflictException(
                    "Ja existe um turno em andamento para esta conversa ("
                            + RULE_CONVERSATION_TURN_IN_PROGRESS
                            + ")",
                    RULE_CONVERSATION_TURN_IN_PROGRESS);
        }
        try {
            int clearedPayloads = 0;
            if (idempotencyKeyRepository != null) {
                // Scrub conversational response payloads before cascading agent_messages while
                // keeping idempotency_keys rows and audit_logs intact for fiscal compliance.
                clearedPayloads =
                        idempotencyKeyRepository.clearResponsePayloadByConversationId(
                                conversationId);
            }
            conversationRepository.delete(conversation);
            conversationRepository.flush();
            log.info(
                    "Conversation deleted by owner conversationId={} clearedIdempotencyPayloads={}",
                    sanitizeForLog(String.valueOf(conversationId)),
                    clearedPayloads);
        } finally {
            activeTurnLocks.remove(conversationId, deleteToken);
        }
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

    private AgentConversation requireOwnedConversationForUpdate(
            UUID conversationId, String ownerSub) {
        if (conversationId == null || ownerSub == null || ownerSub.isBlank()) {
            throw new ResourceNotFoundException("Conversa nao encontrada");
        }
        return conversationRepository
                .findByIdAndOwnerSubNormalizedForUpdate(conversationId, ownerSub.trim())
                .orElseThrow(() -> new ResourceNotFoundException("Conversa nao encontrada"));
    }

    private static int clampListLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_LIST_LIMIT;
        }
        return Math.min(limit, MAX_LIST_LIMIT);
    }
}
