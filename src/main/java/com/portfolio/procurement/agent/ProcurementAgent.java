package com.portfolio.procurement.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.agent.tools.TurnContextCollector;
import com.portfolio.procurement.dto.AgentOrderConfirmRequest;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderConfirmationPreview;
import com.portfolio.procurement.dto.QuickReplyOption;
import com.portfolio.procurement.model.AgentMessage;
import com.portfolio.procurement.model.AgentMessageRole;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import com.portfolio.procurement.security.OperationalRedactionSupport;
import com.portfolio.procurement.service.AgentIntentClassifier;
import com.portfolio.procurement.service.AuditService;
import com.portfolio.procurement.service.CatalogLookupService;
import com.portfolio.procurement.service.ConflictException;
import com.portfolio.procurement.service.ConversationService;
import com.portfolio.procurement.service.DepartmentScopeGuard;
import com.portfolio.procurement.service.IdempotencyService;
import com.portfolio.procurement.service.OrderService;
import com.portfolio.procurement.service.UnprocessableEntityException;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.text.NumberFormat;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

@Component
@BusinessRule(
        id = "RN-19",
        title = "Orquestracao segura do agente sem status derivado de texto livre",
        phase = "AGENT_BOUNDARY",
        summary =
                "Nunca retorna APPROVED/PENDING_APPROVAL sem PO persistida e sanitiza marcadores [MODO: ...] e caracteres de controle/bidi.",
        codes = {
            RuleCode.POLICY_SPLIT_ORDER_ATTEMPT,
            RuleCode.PROMPT_INJECTION_BLOCKED,
            RuleCode.DEPARTMENT_NOT_ALLOWED
        })
@BusinessRule(
        id = "RN-20",
        title = "Fallbacks deterministicos de Shadow IT e estoque interno",
        phase = "AGENT_BOUNDARY",
        summary =
                "Aplica fallback de Shadow IT (ignorando negacao) e estoque/pool SaaS (escopado a mesma clausula) quando o LLM omite submitPurchaseOrder.",
        codes = {
            RuleCode.SHADOW_IT_UNSANCTIONED_TOOL,
            RuleCode.INTERNAL_STOCK_OR_LICENSE_AVAILABLE,
            RuleCode.NEEDS_CLARIFICATION
        })
public final class ProcurementAgent {

    private static final Logger log = LoggerFactory.getLogger(ProcurementAgent.class);
    private static final String SYSTEM_PROMPT_PATH = "prompts/procurement-system.md";
    private static final String READ_ONLY_QUERY_RULE = RuleCode.READ_ONLY_QUERY.code();
    private static final String DEPARTMENT_NOT_ALLOWED_RULE =
            RuleCode.DEPARTMENT_NOT_ALLOWED.code();
    private static final String CONFIRMATION_REQUIRED_RULE = RuleCode.CONFIRMATION_REQUIRED.code();
    private static final String STALE_CONFIRMATION_PREVIEW_RULE =
            RuleCode.STALE_CONFIRMATION_PREVIEW.code();
    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");
    private static final int MAX_ITEM_HINT_LENGTH = 120;
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern MULTI_WHITESPACE_PATTERN = Pattern.compile("\\s+");
    private static final Pattern INTERNAL_MODE_MARKER_PATTERN =
            Pattern.compile(
                    "\\[\\s*MODO\\s*:[^\\]]*(?:\\]|$)",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern EXPLICIT_QUANTITY_PATTERN =
            Pattern.compile(
                    "\\b(?:comprar|compre|adquirir|assinar|pedir|solicitar)\\s+(\\d+)\\b",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern CLAUSE_SPLIT_PATTERN = Pattern.compile("[;,.!?\\r\\n]+");
    private static final Pattern NEGATION_BEFORE_ITEM_PATTERN =
            Pattern.compile(
                    "(?:^|(?<!\\p{L}))(?:nao|sem|nem|nada\\s+de|evit(?:ar|e)|em\\s+vez\\s+de|ao\\s+inves\\s+de|substituir|trocar)"
                            + "(?:\\s+(?:quero|queremos|preciso|precisamos|desejo|desejamos|vou|vamos|pode|podemos|assinar|usar|utilizar|comprar|pedir|solicitar|contratar|adquirir|mais|nenhum[a]?|um[a]?|o|a|os|as|de|do|da|dos|das|conta|contas|licenca|licencas|\\d+)){0,5}\\s*$",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern BOUNDARY_AFTER_QUANTITY_PATTERN =
            Pattern.compile(
                    "(?<!\\p{L})(?:ja\\s+(?:tenho|temos|possuo|possuimos)|nao\\s+(?:quero|preciso|desejo)|em\\s+vez\\s+de|ao\\s+inves\\s+de|mas|porem|contudo|comprar|compre|adquirir|assinar|pedir|solicitar)(?!\\p{L})",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final ChatClient chatClient;
    private final ProcurementTools procurementTools;
    private final CostTracker costTracker;
    private final AuditService auditService;
    private final PurchaseOrderRepository orderRepository;
    private final IdempotencyService idempotencyService;
    private final CatalogItemRepository catalogItemRepository;
    private final CatalogLookupService catalogLookupService;
    private final InternalInventoryRepository inventoryRepository;
    private final OrderService orderService;
    private final ObjectMapper objectMapper;
    private final AgentIntentClassifier intentClassifier;
    private final DepartmentScopeGuard departmentScopeGuard;
    private final ConversationService conversationService;
    private final String systemPrompt;

    public ProcurementAgent(
            ChatClient.Builder chatClientBuilder,
            ProcurementTools procurementTools,
            CostTracker costTracker,
            AuditService auditService,
            PurchaseOrderRepository orderRepository,
            IdempotencyService idempotencyService,
            ObjectMapper objectMapper) {
        this(
                chatClientBuilder,
                procurementTools,
                costTracker,
                auditService,
                orderRepository,
                idempotencyService,
                null,
                null,
                null,
                objectMapper,
                new AgentIntentClassifier(),
                new DepartmentScopeGuard());
    }

    public ProcurementAgent(
            ChatClient.Builder chatClientBuilder,
            ProcurementTools procurementTools,
            CostTracker costTracker,
            AuditService auditService,
            PurchaseOrderRepository orderRepository,
            IdempotencyService idempotencyService,
            CatalogItemRepository catalogItemRepository,
            OrderService orderService,
            ObjectMapper objectMapper) {
        this(
                chatClientBuilder,
                procurementTools,
                costTracker,
                auditService,
                orderRepository,
                idempotencyService,
                catalogItemRepository,
                null,
                orderService,
                objectMapper,
                new AgentIntentClassifier(),
                new DepartmentScopeGuard());
    }

    public ProcurementAgent(
            ChatClient.Builder chatClientBuilder,
            ProcurementTools procurementTools,
            CostTracker costTracker,
            AuditService auditService,
            PurchaseOrderRepository orderRepository,
            IdempotencyService idempotencyService,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            OrderService orderService,
            ObjectMapper objectMapper) {
        this(
                chatClientBuilder,
                procurementTools,
                costTracker,
                auditService,
                orderRepository,
                idempotencyService,
                catalogItemRepository,
                inventoryRepository,
                orderService,
                objectMapper,
                new AgentIntentClassifier(),
                new DepartmentScopeGuard());
    }

    public ProcurementAgent(
            ChatClient.Builder chatClientBuilder,
            ProcurementTools procurementTools,
            CostTracker costTracker,
            AuditService auditService,
            PurchaseOrderRepository orderRepository,
            IdempotencyService idempotencyService,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            OrderService orderService,
            ObjectMapper objectMapper,
            AgentIntentClassifier intentClassifier) {
        this(
                chatClientBuilder,
                procurementTools,
                costTracker,
                auditService,
                orderRepository,
                idempotencyService,
                catalogItemRepository,
                inventoryRepository,
                orderService,
                objectMapper,
                intentClassifier,
                new DepartmentScopeGuard());
    }

    public ProcurementAgent(
            ChatClient.Builder chatClientBuilder,
            ProcurementTools procurementTools,
            CostTracker costTracker,
            AuditService auditService,
            PurchaseOrderRepository orderRepository,
            IdempotencyService idempotencyService,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            OrderService orderService,
            ObjectMapper objectMapper,
            AgentIntentClassifier intentClassifier,
            DepartmentScopeGuard departmentScopeGuard) {
        this(
                chatClientBuilder,
                procurementTools,
                costTracker,
                auditService,
                orderRepository,
                idempotencyService,
                catalogItemRepository,
                inventoryRepository,
                orderService,
                objectMapper,
                intentClassifier,
                departmentScopeGuard,
                null);
    }

    public ProcurementAgent(
            ChatClient.Builder chatClientBuilder,
            ProcurementTools procurementTools,
            CostTracker costTracker,
            AuditService auditService,
            PurchaseOrderRepository orderRepository,
            IdempotencyService idempotencyService,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            OrderService orderService,
            ObjectMapper objectMapper,
            AgentIntentClassifier intentClassifier,
            DepartmentScopeGuard departmentScopeGuard,
            ConversationService conversationService) {
        this(
                chatClientBuilder,
                procurementTools,
                costTracker,
                auditService,
                orderRepository,
                idempotencyService,
                catalogItemRepository,
                inventoryRepository,
                orderService,
                objectMapper,
                intentClassifier,
                departmentScopeGuard,
                conversationService,
                null);
    }

    @Autowired
    public ProcurementAgent(
            ChatClient.Builder chatClientBuilder,
            ProcurementTools procurementTools,
            CostTracker costTracker,
            AuditService auditService,
            PurchaseOrderRepository orderRepository,
            IdempotencyService idempotencyService,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            OrderService orderService,
            ObjectMapper objectMapper,
            AgentIntentClassifier intentClassifier,
            DepartmentScopeGuard departmentScopeGuard,
            ConversationService conversationService,
            CatalogLookupService catalogLookupService) {
        this.chatClient = chatClientBuilder.build();
        this.procurementTools = procurementTools;
        this.costTracker = costTracker;
        this.auditService = auditService;
        this.orderRepository = orderRepository;
        this.idempotencyService = idempotencyService;
        this.catalogItemRepository = catalogItemRepository;
        this.catalogLookupService =
                catalogLookupService != null
                        ? catalogLookupService
                        : (catalogItemRepository != null
                                ? new CatalogLookupService(
                                        catalogItemRepository,
                                        null,
                                        null,
                                        inventoryRepository,
                                        null,
                                        Clock.systemUTC())
                                : null);
        this.inventoryRepository = inventoryRepository;
        this.orderService = orderService;
        this.objectMapper = objectMapper;
        this.intentClassifier =
                intentClassifier != null ? intentClassifier : new AgentIntentClassifier();
        this.departmentScopeGuard =
                departmentScopeGuard != null ? departmentScopeGuard : new DepartmentScopeGuard();
        this.conversationService = conversationService;
        this.systemPrompt = loadSystemPrompt();
    }

    public AgentOrderResponse handleRequest(
            String idempotencyKey, String requester, String message) {
        return handleRequest(idempotencyKey, requester, "TI", message);
    }

    public AgentOrderResponse handleRequest(
            String idempotencyKey, String requester, String department, String message) {
        return handleRequest(idempotencyKey, requester, department, message, null);
    }

    public AgentOrderResponse handleRequest(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId) {
        return handleRequest(idempotencyKey, requester, department, message, conversationId, false);
    }

    public AgentOrderResponse handleRequest(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview) {
        return handleRequest(
                idempotencyKey,
                requester,
                department,
                message,
                conversationId,
                requireConfirmationPreview,
                AgentStepListener.NOOP,
                false);
    }

    public AgentOrderResponse handleRequest(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview,
            boolean privilegedRead) {
        return handleRequest(
                idempotencyKey,
                requester,
                department,
                message,
                conversationId,
                requireConfirmationPreview,
                AgentStepListener.NOOP,
                privilegedRead);
    }

    public AgentOrderResponse handleRequest(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview,
            AgentStepListener stepListener) {
        return handleRequest(
                idempotencyKey,
                requester,
                department,
                message,
                conversationId,
                requireConfirmationPreview,
                stepListener,
                false);
    }

    public AgentOrderResponse handleRequest(
            String idempotencyKey,
            String requester,
            String department,
            String message,
            UUID conversationId,
            boolean requireConfirmationPreview,
            AgentStepListener stepListener,
            boolean privilegedRead) {
        AgentStepListener listener = stepListener != null ? stepListener : AgentStepListener.NOOP;
        String effectiveDepartment =
                department != null && !department.isBlank() ? department.trim() : "TI";
        String requestHash =
                conversationId == null && !requireConfirmationPreview
                        ? idempotencyService.computeAgentHash(
                                requester, effectiveDepartment, message)
                        : idempotencyService.computeAgentHash(
                                requester,
                                effectiveDepartment,
                                message,
                                conversationId,
                                requireConfirmationPreview);

        listener.onStep(
                "VALIDATING_IDEMPOTENCY", "Validando idempotência da requisição...", "IN_PROGRESS");
        // Idempotencia na entrada (fora de @Transactional): evita gasto duplicado de tokens
        Optional<IdempotencyKeyRecord> existing =
                idempotencyService.findAndValidate(idempotencyKey, requestHash);
        if (existing.isPresent()) {
            listener.onStep(
                    "REPLAYING_RESPONSE", "Recuperando resposta idempotente...", "IN_PROGRESS");
            AgentOrderResponse replayed =
                    replayExistingResponse(idempotencyKey, existing.get(), privilegedRead);
            listener.onStep("COMPLETED", "Processamento concluído.", "COMPLETED");
            return replayed;
        }

        boolean lockAcquired = false;
        if (conversationId != null && conversationService != null) {
            // Anti-IDOR: validate ownership (404) before acquiring in-memory lock (avoid 409 oracle
            // and cross-user lock DoS)
            conversationService.validateOwnership(conversationId, requester);
            lockAcquired = conversationService.tryAcquireTurnLock(conversationId, idempotencyKey);
        }
        try {
            List<AgentMessage> history = List.of();
            if (conversationId != null && conversationService != null) {
                listener.onStep(
                        "LOADING_HISTORY", "Carregando histórico da conversa...", "IN_PROGRESS");
                history = conversationService.loadRecentHistory(conversationId, requester);
            }

            listener.onStep(
                    "CLASSIFYING_INTENT", "Analisando intenção da solicitação...", "IN_PROGRESS");
            AgentResponseMode intentMode = intentClassifier.classify(message);
            if (intentMode == AgentResponseMode.QUERY) {
                AgentOrderResponse queryResp =
                        handleReadOnlyQuery(
                                idempotencyKey,
                                requester,
                                effectiveDepartment,
                                message,
                                requestHash,
                                conversationId,
                                history,
                                listener,
                                privilegedRead);
                listener.onStep("COMPLETED", "Processamento concluído.", "COMPLETED");
                return privilegedRead ? queryResp : queryResp.redactForOperational();
            }

            AgentOrderResponse txResp =
                    handleTransactionTurn(
                            idempotencyKey,
                            requester,
                            effectiveDepartment,
                            message,
                            requestHash,
                            intentMode,
                            conversationId,
                            history,
                            requireConfirmationPreview,
                            listener,
                            privilegedRead);
            listener.onStep("COMPLETED", "Processamento concluído.", "COMPLETED");
            return privilegedRead ? txResp : txResp.redactForOperational();
        } finally {
            if (lockAcquired) {
                conversationService.releaseTurnLock(conversationId, idempotencyKey);
            }
        }
    }

    public AgentOrderResponse confirmOrder(
            String idempotencyKey,
            String requester,
            String department,
            AgentOrderConfirmRequest request) {
        return confirmOrder(idempotencyKey, requester, department, request, false);
    }

    public AgentOrderResponse confirmOrder(
            String idempotencyKey,
            String requester,
            String department,
            AgentOrderConfirmRequest request,
            boolean privilegedRead) {
        String effectiveDepartment =
                department != null && !department.isBlank() ? department.trim() : "TI";
        String requestHash =
                idempotencyService.computeAgentConfirmHash(requester, effectiveDepartment, request);

        Optional<IdempotencyKeyRecord> existing =
                idempotencyService.findAndValidate(idempotencyKey, requestHash);
        if (existing.isPresent()) {
            return replayExistingResponse(idempotencyKey, existing.get(), privilegedRead);
        }

        UUID conversationId = request.conversationId();
        boolean lockAcquired = false;
        if (conversationId != null && conversationService != null) {
            // Anti-IDOR: validate ownership (404) before acquiring in-memory lock
            conversationService.validateOwnership(conversationId, requester);
            lockAcquired = conversationService.tryAcquireTurnLock(conversationId, idempotencyKey);
        }
        try {
            if (conversationId != null && conversationService != null) {
                // Validate ownership, non-expired status and ensure preview is still the latest
                // assistant message before committing PO
                validateConfirmationPreviewIsLatest(conversationId, requester, request);
            }
            String sanitizedBeneficiary =
                    DepartmentScopeGuard.sanitizeBeneficiaryTeam(request.beneficiaryTeam());
            String scopeInput =
                    String.join(
                            " | ",
                            request.itemName() != null ? request.itemName() : "",
                            sanitizedBeneficiary != null ? sanitizedBeneficiary : "",
                            request.justification() != null ? request.justification() : "");
            DepartmentScopeGuard.ScopeEvaluation scopeEvaluation =
                    departmentScopeGuard.evaluate(effectiveDepartment, scopeInput);
            if (!scopeEvaluation.allowed()) {
                throw new UnprocessableEntityException(
                        DEPARTMENT_NOT_ALLOWED_RULE, scopeEvaluation.rejectionReason());
            }

            String trimmedRequester = requester.trim();
            CreateOrderRequest createReq =
                    new CreateOrderRequest(
                            trimmedRequester,
                            effectiveDepartment,
                            request.itemName().trim(),
                            request.quantity(),
                            request.supplierId(),
                            request.maxDeliveryDays(),
                            request.justification(),
                            0,
                            0,
                            BigDecimal.ZERO,
                            sanitizedBeneficiary);

            OrderService.ExpectedPreview expectedPreview =
                    new OrderService.ExpectedPreview(
                            request.expectedUnitPrice(),
                            request.expectedTotalAmount(),
                            request.supplierId(),
                            request.expectedExpenseType(),
                            request.expectedApproverRole(),
                            request.expectedPredictedStatus(),
                            request.expectedDeliveryDays());
            OrderService.CreateOrderResult result;
            try {
                result =
                        orderService.confirmOrderForAgent(
                                idempotencyKey, createReq, requestHash, expectedPreview);
            } catch (UnprocessableEntityException ex) {
                if (!privilegedRead) {
                    throw new UnprocessableEntityException(
                            ex.getRuleTriggered(),
                            OperationalRedactionSupport.redactRejectionReason(
                                    ex.getRuleTriggered(), ex.getMessage()));
                }
                throw ex;
            }
            PurchaseOrder po = result.order();
            String resolvedBeneficiary =
                    po.getBeneficiaryTeam() != null
                            ? po.getBeneficiaryTeam()
                            : sanitizedBeneficiary;
            String summaryMessage =
                    po.getRejectionReason() != null
                            ? po.getRejectionReason()
                            : "Pedido #"
                                    + po.getId()
                                    + " confirmado e registrado com status "
                                    + po.getStatus().name()
                                    + ".";

            AgentOrderResponse confirmedResponse =
                    new AgentOrderResponse(
                            idempotencyKey,
                            conversationId,
                            AgentResponseMode.TRANSACTION,
                            po.getId(),
                            po.getStatus(),
                            po.getExpenseType(),
                            po.getTotalAmount(),
                            po.getRequiredApproverRole(),
                            po.getRuleTriggered(),
                            resolvedBeneficiary,
                            summaryMessage,
                            buildDeterministicQuickReplies(
                                    AgentResponseMode.TRANSACTION,
                                    po.getStatus(),
                                    new TurnContextCollector(),
                                    privilegedRead),
                            List.of(),
                            List.of(),
                            List.of(),
                            null,
                            0,
                            0,
                            BigDecimal.ZERO);

            if (!privilegedRead) {
                confirmedResponse = confirmedResponse.redactForOperational();
            }

            confirmedResponse =
                    persistConversationTurnAfterCommittedOrder(
                            conversationId,
                            trimmedRequester,
                            effectiveDepartment,
                            "Confirmar envio: "
                                    + request.quantity()
                                    + "x "
                                    + request.itemName().trim(),
                            confirmedResponse,
                            po.getId());

            if (result.created()) {
                Optional<AgentOrderResponse> raceWinner =
                        persistIdempotencyPayloadOrReplay(
                                idempotencyKey,
                                requestHash,
                                po.getId(),
                                confirmedResponse,
                                privilegedRead);
                if (raceWinner.isPresent()) {
                    return raceWinner.get();
                }
            } else {
                Optional<IdempotencyKeyRecord> winner =
                        idempotencyService.findAndValidate(idempotencyKey, requestHash);
                if (winner.isPresent() && winner.get().getResponsePayload() != null) {
                    return replayExistingResponse(idempotencyKey, winner.get(), privilegedRead);
                }
            }

            log.info(
                    "Agent confirmed order idempotencyKey={} poId={} status={} created={}",
                    sanitizeForLog(idempotencyKey),
                    po.getId(),
                    po.getStatus().name(),
                    result.created());
            return confirmedResponse;
        } finally {
            if (lockAcquired) {
                conversationService.releaseTurnLock(conversationId, idempotencyKey);
            }
        }
    }

    private AgentOrderResponse handleReadOnlyQuery(
            String idempotencyKey,
            String requester,
            String effectiveDepartment,
            String message,
            String requestHash,
            UUID conversationId,
            List<AgentMessage> history,
            AgentStepListener listener,
            boolean privilegedRead) {
        TurnContextCollector turnCollector = new TurnContextCollector(listener);
        listener.onStep(
                "EXECUTING_AGENT", "Processando consulta com o assistente...", "IN_PROGRESS");
        Map<String, Object> queryToolContext =
                Map.of(
                        ProcurementTools.CTX_RESPONSE_MODE,
                        AgentResponseMode.QUERY,
                        ProcurementTools.CTX_REQUESTER,
                        requester.trim(),
                        ProcurementTools.CTX_DEPARTMENT,
                        effectiveDepartment,
                        ProcurementTools.CTX_TURN_COLLECTOR,
                        turnCollector,
                        ProcurementTools.CTX_PRIVILEGED_READ,
                        privilegedRead);

        List<Message> queryMessages =
                buildConversationMessages(
                        history,
                        "[MODO: QUERY READ-ONLY] consulta: "
                                + sanitizeUntrustedProtocolMarkers(message));
        ChatResponse response =
                chatClient
                        .prompt()
                        .system(systemPrompt)
                        .messages(queryMessages)
                        .toolCallbacks(
                                resolveToolCallbacks(AgentResponseMode.QUERY, privilegedRead))
                        .toolContext(queryToolContext)
                        .call()
                        .chatResponse();

        String content =
                extractContent(response, "Nao foi possivel obter dados para responder a consulta.");
        int promptTokens = extractPromptTokens(response);
        int completionTokens = extractCompletionTokens(response);
        BigDecimal cost = costTracker.estimateAndRecordCostUsd(promptTokens, completionTokens);

        List<QuickReplyOption> quickReplies =
                buildDeterministicQuickReplies(
                        AgentResponseMode.QUERY, null, turnCollector, privilegedRead);

        AgentOrderResponse queryResponse =
                new AgentOrderResponse(
                        idempotencyKey,
                        conversationId,
                        AgentResponseMode.QUERY,
                        null,
                        null,
                        null,
                        BigDecimal.ZERO,
                        null,
                        READ_ONLY_QUERY_RULE,
                        null,
                        content,
                        quickReplies,
                        turnCollector.catalogOptions(),
                        turnCollector.orderSummaries(),
                        turnCollector.budgetSummaries(),
                        promptTokens,
                        completionTokens,
                        cost);

        if (!privilegedRead) {
            queryResponse = queryResponse.redactForOperational();
        }

        queryResponse =
                persistConversationTurnIfEnabled(
                        conversationId, requester, effectiveDepartment, message, queryResponse);

        Optional<AgentOrderResponse> raceWinner =
                persistIdempotencyPayloadOrReplay(
                        idempotencyKey, requestHash, null, queryResponse, privilegedRead);
        if (raceWinner.isPresent()) {
            return raceWinner.get();
        }

        auditService.record(
                null,
                requester.trim(),
                null,
                "QUERY",
                READ_ONLY_QUERY_RULE,
                content,
                promptTokens,
                completionTokens,
                cost);

        log.info(
                "Agent handled QUERY idempotencyKey={} tokens={}/{} cost={}",
                sanitizeForLog(idempotencyKey),
                promptTokens,
                completionTokens,
                cost);
        return queryResponse;
    }

    private AgentOrderResponse handleTransactionTurn(
            String idempotencyKey,
            String requester,
            String effectiveDepartment,
            String message,
            String requestHash,
            AgentResponseMode intentMode,
            UUID conversationId,
            List<AgentMessage> history,
            boolean requireConfirmationPreview,
            AgentStepListener listener,
            boolean privilegedRead) {
        listener.onStep("CHECKING_SCOPE", "Verificando escopo do departamento...", "IN_PROGRESS");
        DepartmentScopeGuard.ScopeEvaluation scopeEvaluation =
                departmentScopeGuard.evaluate(effectiveDepartment, message);
        if (!scopeEvaluation.allowed()) {
            return handleDepartmentRejected(
                    idempotencyKey,
                    requester,
                    effectiveDepartment,
                    message,
                    requestHash,
                    scopeEvaluation,
                    conversationId,
                    privilegedRead);
        }
        String beneficiaryTeam = scopeEvaluation.beneficiaryTeam();
        if (beneficiaryTeam == null && history != null && !history.isEmpty()) {
            beneficiaryTeam = resolveBeneficiaryTeamFromHistory(history);
        }
        if (beneficiaryTeam == null && conversationId != null && conversationService != null) {
            beneficiaryTeam =
                    conversationService
                            .findLatestBeneficiaryTeam(conversationId, requester)
                            .orElse(null);
        }

        TurnContextCollector turnCollector = new TurnContextCollector(listener);
        listener.onStep("EXECUTING_AGENT", "Processando pedido com o assistente...", "IN_PROGRESS");
        Map<String, Object> toolContext = new HashMap<>();
        toolContext.put(ProcurementTools.CTX_RESPONSE_MODE, AgentResponseMode.TRANSACTION);
        toolContext.put(ProcurementTools.CTX_IDEMPOTENCY_KEY, idempotencyKey);
        toolContext.put(ProcurementTools.CTX_REQUESTER, requester.trim());
        toolContext.put(ProcurementTools.CTX_DEPARTMENT, effectiveDepartment);
        toolContext.put(ProcurementTools.CTX_REQUEST_HASH, requestHash);
        toolContext.put(ProcurementTools.CTX_SUBMITTED_GUARD, new AtomicBoolean(false));
        toolContext.put(ProcurementTools.CTX_TURN_COLLECTOR, turnCollector);
        toolContext.put(
                ProcurementTools.CTX_REQUIRE_CONFIRMATION_PREVIEW, requireConfirmationPreview);
        toolContext.put(ProcurementTools.CTX_IS_MULTI_TURN, history != null && !history.isEmpty());
        toolContext.put(ProcurementTools.CTX_PRIVILEGED_READ, privilegedRead);
        if (beneficiaryTeam != null && !beneficiaryTeam.isBlank()) {
            toolContext.put(ProcurementTools.CTX_BENEFICIARY_TEAM, beneficiaryTeam);
        }

        List<Message> promptMessages =
                buildConversationMessages(
                        history, "pedido: " + sanitizeUntrustedProtocolMarkers(message));

        ChatResponse response =
                chatClient
                        .prompt()
                        .system(systemPrompt)
                        .messages(promptMessages)
                        .toolCallbacks(
                                resolveToolCallbacks(AgentResponseMode.TRANSACTION, privilegedRead))
                        .toolContext(toolContext)
                        .call()
                        .chatResponse();

        String content = extractContent(response, "Dados insuficientes para processar o pedido.");
        int promptTokens = extractPromptTokens(response);
        int completionTokens = extractCompletionTokens(response);
        BigDecimal cost = costTracker.estimateAndRecordCostUsd(promptTokens, completionTokens);

        // Fonte unica de verdade: deriva status/valores exclusivamente da entidade PurchaseOrder
        // persistida
        Optional<PurchaseOrder> createdOrder = orderRepository.findByIdempotencyKey(idempotencyKey);
        OrderConfirmationPreview pendingPreview = turnCollector.confirmationPreview();
        if (createdOrder.isEmpty() && pendingPreview != null) {
            listener.onStep(
                    "PREPARING_PREVIEW", "Preparando resumo para confirmação...", "IN_PROGRESS");
            String previewSummary = buildConfirmationSummaryText(pendingPreview);
            AgentOrderResponse previewResponse =
                    new AgentOrderResponse(
                            idempotencyKey,
                            conversationId,
                            AgentResponseMode.CLARIFICATION,
                            null,
                            OrderStatus.NEEDS_CLARIFICATION,
                            pendingPreview.expenseType(),
                            pendingPreview.totalAmount(),
                            pendingPreview.expectedApproverRole(),
                            CONFIRMATION_REQUIRED_RULE,
                            pendingPreview.beneficiaryTeam() != null
                                    ? pendingPreview.beneficiaryTeam()
                                    : beneficiaryTeam,
                            previewSummary,
                            List.of(),
                            turnCollector.catalogOptions(),
                            turnCollector.orderSummaries(),
                            turnCollector.budgetSummaries(),
                            pendingPreview,
                            promptTokens,
                            completionTokens,
                            cost);

            if (!privilegedRead) {
                previewResponse = previewResponse.redactForOperational();
            }

            previewResponse =
                    persistConversationTurnIfEnabled(
                            conversationId,
                            requester,
                            effectiveDepartment,
                            message,
                            previewResponse);

            Optional<AgentOrderResponse> raceWinner =
                    persistIdempotencyPayloadOrReplay(
                            idempotencyKey, requestHash, null, previewResponse, privilegedRead);
            if (raceWinner.isPresent()) {
                return raceWinner.get();
            }

            auditService.record(
                    null,
                    requester.trim(),
                    pendingPreview.supplierId(),
                    CONFIRMATION_REQUIRED_RULE,
                    CONFIRMATION_REQUIRED_RULE,
                    previewSummary,
                    promptTokens,
                    completionTokens,
                    cost);

            log.info(
                    "Agent generated confirmation preview idempotencyKey={} item={} qty={} total={} tokens={}/{} cost={}",
                    sanitizeForLog(idempotencyKey),
                    sanitizeForLog(pendingPreview.itemName()),
                    pendingPreview.quantity(),
                    pendingPreview.totalAmount(),
                    promptTokens,
                    completionTokens,
                    cost);
            return previewResponse;
        }
        boolean poCreated = !Boolean.FALSE.equals(turnCollector.poCreated());
        if (createdOrder.isEmpty()
                && intentMode == AgentResponseMode.TRANSACTION
                && !intentClassifier.hasInterrogativeOrConditionalMarker(message)
                && (catalogLookupService != null || catalogItemRepository != null)
                && orderService != null
                && message != null
                && !message.isBlank()) {
            Optional<OrderService.CreateOrderResult> fallbackResult =
                    tryDeterministicFallbacks(
                            idempotencyKey,
                            requester,
                            effectiveDepartment,
                            message,
                            requestHash,
                            beneficiaryTeam);
            if (fallbackResult.isPresent()) {
                createdOrder = Optional.of(fallbackResult.get().order());
                poCreated = fallbackResult.get().created();
            }
        }

        if (createdOrder.isPresent()) {
            PurchaseOrder po = createdOrder.get();
            List<QuickReplyOption> quickReplies =
                    buildDeterministicQuickReplies(
                            AgentResponseMode.TRANSACTION,
                            po.getStatus(),
                            turnCollector,
                            privilegedRead);
            String resolvedBeneficiary =
                    po.getBeneficiaryTeam() != null ? po.getBeneficiaryTeam() : beneficiaryTeam;
            AgentOrderResponse agentResponse =
                    new AgentOrderResponse(
                            idempotencyKey,
                            conversationId,
                            AgentResponseMode.TRANSACTION,
                            po.getId(),
                            po.getStatus(),
                            po.getExpenseType(),
                            po.getTotalAmount(),
                            po.getRequiredApproverRole(),
                            po.getRuleTriggered(),
                            resolvedBeneficiary,
                            po.getRejectionReason() != null ? po.getRejectionReason() : content,
                            quickReplies,
                            turnCollector.catalogOptions(),
                            turnCollector.orderSummaries(),
                            turnCollector.budgetSummaries(),
                            promptTokens,
                            completionTokens,
                            cost);

            if (!privilegedRead) {
                agentResponse = agentResponse.redactForOperational();
            }

            agentResponse =
                    persistConversationTurnAfterCommittedOrder(
                            conversationId,
                            requester,
                            effectiveDepartment,
                            message,
                            agentResponse,
                            po.getId());

            if (poCreated) {
                Optional<AgentOrderResponse> raceWinner =
                        persistIdempotencyPayloadOrReplay(
                                idempotencyKey,
                                requestHash,
                                po.getId(),
                                agentResponse,
                                privilegedRead);
                if (raceWinner.isPresent()) {
                    return raceWinner.get();
                }

                auditService.record(
                        po.getId(),
                        requester.trim(),
                        po.getSupplierId(),
                        "AGENT_TELEMETRY",
                        po.getRuleTriggered() != null ? po.getRuleTriggered() : "AGENT_EXECUTION",
                        content,
                        promptTokens,
                        completionTokens,
                        cost);
            } else {
                Optional<IdempotencyKeyRecord> winner =
                        idempotencyService.findAndValidate(idempotencyKey, requestHash);
                if (winner.isPresent() && winner.get().getResponsePayload() != null) {
                    return replayExistingResponse(idempotencyKey, winner.get(), privilegedRead);
                }
            }

            log.info(
                    "Agent handled idempotencyKey={} poId={} status={} created={} tokens={}/{} cost={}",
                    sanitizeForLog(idempotencyKey),
                    po.getId(),
                    po.getStatus().name(),
                    poCreated,
                    promptTokens,
                    completionTokens,
                    cost);
            return agentResponse;
        }

        // Sem PO persistido: status nunca e derivado de texto livre do LLM; REJECTED exige sinal
        // deterministico validado via allowlist no TurnContextCollector
        ProcurementTools.PolicyRejectionSignal policyRejection = turnCollector.policyRejection();
        boolean deterministicReject =
                policyRejection != null
                        && ProcurementTools.ALLOWED_POLICY_REJECTION_RULES.contains(
                                policyRejection.ruleCode());
        OrderStatus fallbackStatus =
                deterministicReject ? OrderStatus.REJECTED : OrderStatus.NEEDS_CLARIFICATION;
        boolean uncatalogedNotFound =
                !deterministicReject && turnCollector.isUncatalogedItemNotFound();
        String fallbackRule =
                deterministicReject
                        ? policyRejection.ruleCode()
                        : (uncatalogedNotFound ? "CATALOG_ITEM_NOT_FOUND" : "NEEDS_CLARIFICATION");
        AgentResponseMode resolvedMode =
                deterministicReject
                        ? AgentResponseMode.TRANSACTION
                        : AgentResponseMode.CLARIFICATION;
        String resolvedContent = deterministicReject ? policyRejection.reason() : content;
        List<QuickReplyOption> quickReplies =
                buildDeterministicQuickReplies(
                        resolvedMode, fallbackStatus, turnCollector, privilegedRead);

        AgentOrderResponse clarifyResponse =
                new AgentOrderResponse(
                        idempotencyKey,
                        conversationId,
                        resolvedMode,
                        null,
                        fallbackStatus,
                        null,
                        BigDecimal.ZERO,
                        null,
                        fallbackRule,
                        beneficiaryTeam,
                        resolvedContent,
                        quickReplies,
                        turnCollector.catalogOptions(),
                        turnCollector.orderSummaries(),
                        turnCollector.budgetSummaries(),
                        promptTokens,
                        completionTokens,
                        cost);

        if (!privilegedRead) {
            clarifyResponse = clarifyResponse.redactForOperational();
        }

        clarifyResponse =
                persistConversationTurnIfEnabled(
                        conversationId, requester, effectiveDepartment, message, clarifyResponse);

        Optional<AgentOrderResponse> raceWinner =
                persistIdempotencyPayloadOrReplay(
                        idempotencyKey, requestHash, null, clarifyResponse, privilegedRead);
        if (raceWinner.isPresent()) {
            return raceWinner.get();
        }

        auditService.record(
                null,
                requester.trim(),
                null,
                fallbackStatus.name(),
                fallbackRule,
                resolvedContent,
                promptTokens,
                completionTokens,
                cost);

        log.info(
                "Agent handled idempotencyKey={} mode={} status={} tokens={}/{} cost={}",
                sanitizeForLog(idempotencyKey),
                resolvedMode.name(),
                fallbackStatus.name(),
                promptTokens,
                completionTokens,
                cost);
        return clarifyResponse;
    }

    private AgentOrderResponse handleDepartmentRejected(
            String idempotencyKey,
            String requester,
            String effectiveDepartment,
            String message,
            String requestHash,
            DepartmentScopeGuard.ScopeEvaluation scopeEvaluation,
            UUID conversationId,
            boolean privilegedRead) {
        String blockedDepartment = scopeEvaluation.blockedDepartment();
        String reason = scopeEvaluation.rejectionReason();
        String safeItemHint = buildSafeItemHint(message);
        int qty = extractExplicitQuantity(message).orElse(1);

        if (orderService != null) {
            CreateOrderRequest blockedRequest =
                    new CreateOrderRequest(
                            requester.trim(),
                            blockedDepartment,
                            safeItemHint,
                            qty,
                            null,
                            null,
                            reason,
                            0,
                            0,
                            BigDecimal.ZERO);
            OrderService.CreateOrderResult result =
                    orderService.createOrderForAgent(idempotencyKey, blockedRequest, requestHash);
            PurchaseOrder po = result.order();
            log.info(
                    "DepartmentScopeGuard rejected idempotencyKey={} blockedDept={} poId={} created={}",
                    sanitizeForLog(idempotencyKey),
                    sanitizeForLog(blockedDepartment),
                    po.getId(),
                    result.created());
            AgentOrderResponse rejected =
                    new AgentOrderResponse(
                            idempotencyKey,
                            conversationId,
                            AgentResponseMode.TRANSACTION,
                            po.getId(),
                            po.getStatus(),
                            po.getExpenseType(),
                            po.getTotalAmount(),
                            po.getRequiredApproverRole(),
                            po.getRuleTriggered(),
                            null,
                            po.getRejectionReason() != null ? po.getRejectionReason() : reason,
                            buildDeterministicQuickReplies(
                                    AgentResponseMode.TRANSACTION,
                                    OrderStatus.REJECTED,
                                    new TurnContextCollector(),
                                    privilegedRead),
                            List.of(),
                            List.of(),
                            List.of(),
                            0,
                            0,
                            BigDecimal.ZERO);
            if (!privilegedRead) {
                rejected = rejected.redactForOperational();
            }
            rejected =
                    persistConversationTurnAfterCommittedOrder(
                            conversationId,
                            requester,
                            effectiveDepartment,
                            message,
                            rejected,
                            po.getId());
            if (result.created()) {
                Optional<AgentOrderResponse> raceWinner =
                        persistIdempotencyPayloadOrReplay(
                                idempotencyKey, requestHash, po.getId(), rejected, privilegedRead);
                if (raceWinner.isPresent()) {
                    return raceWinner.get();
                }
            } else {
                Optional<IdempotencyKeyRecord> winner =
                        idempotencyService.findAndValidate(idempotencyKey, requestHash);
                if (winner.isPresent() && winner.get().getResponsePayload() != null) {
                    return replayExistingResponse(idempotencyKey, winner.get(), privilegedRead);
                }
            }
            return rejected;
        }

        AgentOrderResponse rejectedResponse =
                new AgentOrderResponse(
                        idempotencyKey,
                        conversationId,
                        AgentResponseMode.TRANSACTION,
                        null,
                        OrderStatus.REJECTED,
                        null,
                        BigDecimal.ZERO,
                        null,
                        DEPARTMENT_NOT_ALLOWED_RULE,
                        null,
                        reason,
                        buildDeterministicQuickReplies(
                                AgentResponseMode.TRANSACTION,
                                OrderStatus.REJECTED,
                                new TurnContextCollector(),
                                privilegedRead),
                        List.of(),
                        List.of(),
                        List.of(),
                        0,
                        0,
                        BigDecimal.ZERO);
        if (!privilegedRead) {
            rejectedResponse = rejectedResponse.redactForOperational();
        }
        rejectedResponse =
                persistConversationTurnIfEnabled(
                        conversationId, requester, effectiveDepartment, message, rejectedResponse);
        Optional<AgentOrderResponse> raceWinner =
                persistIdempotencyPayloadOrReplay(
                        idempotencyKey, requestHash, null, rejectedResponse, privilegedRead);
        if (raceWinner.isPresent()) {
            return raceWinner.get();
        }
        auditService.record(
                null,
                requester.trim(),
                null,
                OrderStatus.REJECTED.name(),
                DEPARTMENT_NOT_ALLOWED_RULE,
                reason,
                0,
                0,
                BigDecimal.ZERO);
        return rejectedResponse;
    }

    private static String sanitizeUntrustedProtocolMarkers(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String withoutFormat = stripInvisibleFormatChars(raw);
        String stripped = INTERNAL_MODE_MARKER_PATTERN.matcher(withoutFormat).replaceAll(" ");
        return MULTI_WHITESPACE_PATTERN.matcher(stripped).replaceAll(" ").trim();
    }

    private static String stripInvisibleFormatChars(String input) {
        StringBuilder sb = new StringBuilder(input.length());
        int i = 0;
        while (i < input.length()) {
            int cp = input.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.getType(cp) != Character.FORMAT) {
                sb.appendCodePoint(cp);
            }
        }
        return sb.toString();
    }

    private static String buildSafeItemHint(String message) {
        if (message == null || message.isBlank()) {
            return "solicitacao-fora-de-escopo";
        }
        StringBuilder sb = new StringBuilder(Math.min(message.length(), MAX_ITEM_HINT_LENGTH * 2));
        boolean prevSpace = true;
        int i = 0;
        while (i < message.length()) {
            int cp = message.codePointAt(i);
            i += Character.charCount(cp);
            int type = Character.getType(cp);
            if (type == Character.FORMAT) {
                continue;
            }
            if (type == Character.CONTROL || Character.isWhitespace(cp)) {
                if (!prevSpace) {
                    sb.append(' ');
                    prevSpace = true;
                }
                continue;
            }
            sb.appendCodePoint(cp);
            prevSpace = false;
        }
        String cleaned = sb.toString().trim();
        if (cleaned.isEmpty()) {
            return "solicitacao-fora-de-escopo";
        }
        return cleaned.length() > MAX_ITEM_HINT_LENGTH
                ? cleaned.substring(0, MAX_ITEM_HINT_LENGTH)
                : cleaned;
    }

    private record NormalizedClause(String rawTrimmed, String normalized) {}

    private record FallbackCatalogItem(
            CatalogLookupService.CatalogItemSnapshot snapshot, String normalizedItemName) {}

    private record StockFallbackCandidate(
            CatalogLookupService.CatalogItemSnapshot item, int quantity) {}

    private Optional<OrderService.CreateOrderResult> tryDeterministicFallbacks(
            String idempotencyKey,
            String requester,
            String effectiveDepartment,
            String message,
            String requestHash,
            String beneficiaryTeam) {
        List<NormalizedClause> clauses = splitAndNormalizeClauses(message);
        if (clauses.isEmpty() || catalogLookupService == null) {
            return Optional.empty();
        }
        List<FallbackCatalogItem> catalogItems =
                catalogLookupService.getCatalogSnapshot().stream()
                        .filter(item -> item.itemName() != null && !item.itemName().isBlank())
                        .map(
                                item ->
                                        new FallbackCatalogItem(
                                                item, normalizeForMatching(item.itemName())))
                        .filter(entry -> !entry.normalizedItemName().isEmpty())
                        .toList();

        Optional<CatalogLookupService.CatalogItemSnapshot> unsanctionedItem =
                catalogItems.stream()
                        .filter(entry -> !entry.snapshot().sanctioned())
                        .filter(
                                entry ->
                                        containsNonNegatedWholeItemName(
                                                clauses, entry.normalizedItemName()))
                        .map(FallbackCatalogItem::snapshot)
                        .findFirst();
        if (unsanctionedItem.isPresent()) {
            CatalogLookupService.CatalogItemSnapshot shadowItem = unsanctionedItem.get();
            CreateOrderRequest fallbackOrder =
                    new CreateOrderRequest(
                            requester.trim(),
                            effectiveDepartment,
                            shadowItem.itemName(),
                            1,
                            null,
                            null,
                            null,
                            null,
                            null,
                            null,
                            beneficiaryTeam);
            OrderService.CreateOrderResult result =
                    orderService.createOrder(idempotencyKey, fallbackOrder, requestHash);
            PurchaseOrder po = result.order();
            log.info(
                    "Deterministic Shadow IT fallback triggered idempotencyKey={} item={} poId={} created={}",
                    sanitizeForLog(idempotencyKey),
                    sanitizeForLog(shadowItem.itemName()),
                    po.getId(),
                    result.created());
            return Optional.of(result);
        }

        if (inventoryRepository != null && "TI".equalsIgnoreCase(effectiveDepartment)) {
            Optional<StockFallbackCandidate> candidate =
                    findInStockFallbackCandidate(clauses, catalogItems);
            if (candidate.isPresent()) {
                CatalogLookupService.CatalogItemSnapshot stockItem = candidate.get().item();
                int requestedQty = candidate.get().quantity();
                CreateOrderRequest fallbackOrder =
                        new CreateOrderRequest(
                                requester.trim(),
                                effectiveDepartment,
                                stockItem.itemName(),
                                requestedQty,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                beneficiaryTeam);
                OrderService.CreateOrderResult result =
                        orderService.createOrder(idempotencyKey, fallbackOrder, requestHash);
                PurchaseOrder po = result.order();
                log.info(
                        "Deterministic internal inventory fallback triggered idempotencyKey={} item={} qty={} poId={} created={}",
                        sanitizeForLog(idempotencyKey),
                        sanitizeForLog(stockItem.itemName()),
                        requestedQty,
                        po.getId(),
                        result.created());
                return Optional.of(result);
            }
        }
        return Optional.empty();
    }

    private static List<NormalizedClause> splitAndNormalizeClauses(String message) {
        if (message == null || message.isBlank()) {
            return List.of();
        }
        String[] parts = CLAUSE_SPLIT_PATTERN.split(message);
        List<NormalizedClause> clauses = new ArrayList<>(parts.length);
        for (String part : parts) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                clauses.add(new NormalizedClause(trimmed, normalizeForMatching(trimmed)));
            }
        }
        return clauses;
    }

    private Optional<StockFallbackCandidate> findInStockFallbackCandidate(
            List<NormalizedClause> clauses, List<FallbackCatalogItem> catalogItems) {
        List<StockFallbackCandidate> candidates = new ArrayList<>();
        Set<Long> hardwareIds = new HashSet<>();
        Set<String> saasCapKeys = new HashSet<>();

        for (NormalizedClause clause : clauses) {
            String trimmedClause = clause.rawTrimmed();
            Matcher matcher = EXPLICIT_QUANTITY_PATTERN.matcher(trimmedClause);
            while (matcher.find()) {
                int requestedQty;
                try {
                    requestedQty = Integer.parseInt(matcher.group(1));
                } catch (NumberFormatException e) {
                    continue;
                }
                if (requestedQty <= 0) {
                    continue;
                }
                String prefixBeforeVerb = trimmedClause.substring(0, matcher.start());
                if (isNegatedImmediatelyBefore(prefixBeforeVerb)) {
                    continue;
                }
                String trailingSegment =
                        extractSegmentBoundToQuantity(trimmedClause, matcher.end());
                if (trailingSegment.isBlank()) {
                    continue;
                }
                for (FallbackCatalogItem entry : catalogItems) {
                    CatalogLookupService.CatalogItemSnapshot item = entry.snapshot();
                    if (!item.sanctioned()) {
                        continue;
                    }
                    if (!containsNonNegatedWholeItemNameInNormalizedClause(
                            trailingSegment, entry.normalizedItemName())) {
                        continue;
                    }
                    candidates.add(new StockFallbackCandidate(item, requestedQty));
                    if ((item.category() == ItemCategory.HARDWARE
                                    || item.category() == ItemCategory.PERIPHERAL)
                            && item.id() != null) {
                        hardwareIds.add(item.id());
                    } else if (item.category() == ItemCategory.SAAS
                            && item.capabilityKey() != null) {
                        saasCapKeys.add(item.capabilityKey());
                    }
                }
            }
        }

        if (candidates.isEmpty()) {
            return Optional.empty();
        }

        Map<Long, Integer> hardwareStockByItemId = new HashMap<>();
        if (!hardwareIds.isEmpty()) {
            for (InternalInventory lot :
                    inventoryRepository
                            .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                    hardwareIds, InventoryType.HARDWARE_STOCK, 0)) {
                int qty = lot.getAvailableQuantity() != null ? lot.getAvailableQuantity() : 0;
                if (qty > 0 && lot.getCatalogItemId() != null) {
                    hardwareStockByItemId.merge(lot.getCatalogItemId(), qty, Integer::sum);
                }
            }
        }
        Map<String, Integer> saasPoolByCapabilityKey = new HashMap<>();
        if (!saasCapKeys.isEmpty()) {
            for (InternalInventory lot :
                    inventoryRepository
                            .findByCapabilityKeyInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                    saasCapKeys, InventoryType.SAAS_LICENSE_POOL, 0)) {
                int qty = lot.getAvailableQuantity() != null ? lot.getAvailableQuantity() : 0;
                if (qty > 0 && lot.getCapabilityKey() != null) {
                    saasPoolByCapabilityKey.merge(lot.getCapabilityKey(), qty, Integer::sum);
                }
            }
        }

        for (StockFallbackCandidate candidate : candidates) {
            int available =
                    availableInternalQuantityFromMaps(
                            candidate.item(), hardwareStockByItemId, saasPoolByCapabilityKey);
            if (available >= candidate.quantity()) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private static String extractSegmentBoundToQuantity(String clause, int afterQuantityIndex) {
        String normalizedRemainder = normalizeForMatching(clause.substring(afterQuantityIndex));
        Matcher boundary = BOUNDARY_AFTER_QUANTITY_PATTERN.matcher(normalizedRemainder);
        if (boundary.find()) {
            return normalizedRemainder.substring(0, boundary.start()).trim();
        }
        return normalizedRemainder.trim();
    }

    private ToolCallback[] resolveToolCallbacks(AgentResponseMode mode, boolean privilegedRead) {
        return Optional.ofNullable(procurementTools.toolCallbacksFor(mode, privilegedRead))
                .orElseGet(
                        () ->
                                Arrays.stream(ToolCallbacks.from(procurementTools))
                                        .filter(
                                                cb -> {
                                                    String name = cb.getToolDefinition().name();
                                                    if (mode == AgentResponseMode.QUERY
                                                            && (ProcurementTools.SUBMIT_TOOL_NAME
                                                                            .equals(name)
                                                                    || ProcurementTools
                                                                            .REPORT_POLICY_REJECTION_TOOL_NAME
                                                                            .equals(name))) {
                                                        return false;
                                                    }
                                                    if (!privilegedRead
                                                            && (ProcurementTools
                                                                            .GET_DEPARTMENT_BUDGETS_TOOL_NAME
                                                                            .equals(name)
                                                                    || ProcurementTools
                                                                            .LIST_QUOTES_FOR_ITEM_TOOL_NAME
                                                                            .equals(name))) {
                                                        return false;
                                                    }
                                                    return true;
                                                })
                                        .toArray(ToolCallback[]::new));
    }

    private static List<QuickReplyOption> buildDeterministicQuickReplies(
            AgentResponseMode mode,
            OrderStatus status,
            TurnContextCollector collector,
            boolean privilegedRead) {
        if (mode == AgentResponseMode.QUERY) {
            List<QuickReplyOption> chips = new ArrayList<>();
            if (privilegedRead) {
                chips.add(
                        new QuickReplyOption(
                                "Consultar meu orçamento", "Qual meu orçamento disponível?"));
            }
            chips.add(
                    new QuickReplyOption(
                            "Meus pedidos recentes", "Quais são meus pedidos recentes?"));
            chips.add(
                    new QuickReplyOption(
                            "Catálogo homologado", "Quais itens estão homologados no catálogo?"));
            return QuickReplyOption.sanitizeList(chips);
        }

        if (mode == AgentResponseMode.CLARIFICATION) {
            List<CatalogLookupResponse> sanctionedOptions =
                    collector.catalogOptions().stream()
                            .filter(CatalogLookupResponse::sanctioned)
                            .toList();
            if (sanctionedOptions.size() == 1) {
                String itemName = sanctionedOptions.getFirst().itemName();
                return QuickReplyOption.sanitizeList(
                        List.of(
                                new QuickReplyOption(
                                        "1 unidade", "1 unidade de " + itemName + ", sem pressa"),
                                new QuickReplyOption(
                                        "2 unidades", "2 unidades de " + itemName + ", sem pressa"),
                                new QuickReplyOption(
                                        "3 unidades", "3 unidades de " + itemName + ", sem pressa"),
                                new QuickReplyOption(
                                        "Informar prazo urgente",
                                        "1 unidade de "
                                                + itemName
                                                + " com entrega em ate 3 dias")));
            }
            if (sanctionedOptions.size() > 1) {
                List<QuickReplyOption> chips = new ArrayList<>();
                for (int i = 0; i < Math.min(3, sanctionedOptions.size()); i++) {
                    String itemName = sanctionedOptions.get(i).itemName();
                    chips.add(
                            new QuickReplyOption(
                                    "Escolher " + itemName,
                                    "1 unidade de " + itemName + ", sem pressa"));
                }
                if (privilegedRead) {
                    chips.add(
                            new QuickReplyOption(
                                    "Consultar meu orçamento", "Qual meu orçamento disponível?"));
                }
                return QuickReplyOption.sanitizeList(chips);
            }
            List<QuickReplyOption> chips = new ArrayList<>();
            chips.add(
                    new QuickReplyOption(
                            "Ver softwares homologados",
                            "Quais softwares SaaS estão homologados no catálogo?"));
            chips.add(
                    new QuickReplyOption(
                            "Catálogo homologado", "Quais itens estão homologados no catálogo?"));
            if (privilegedRead) {
                chips.add(
                        new QuickReplyOption(
                                "Consultar meu orçamento", "Qual meu orçamento disponível?"));
            }
            return QuickReplyOption.sanitizeList(chips);
        }

        if (status == OrderStatus.REJECTED) {
            List<QuickReplyOption> chips = new ArrayList<>();
            chips.add(
                    new QuickReplyOption(
                            "Ver alternativas homologadas",
                            "Quais alternativas homologadas existem no catálogo?"));
            if (privilegedRead) {
                chips.add(
                        new QuickReplyOption(
                                "Consultar meu orçamento", "Qual meu orçamento disponível?"));
            }
            chips.add(
                    new QuickReplyOption(
                            "Meus pedidos recentes", "Quais são meus pedidos recentes?"));
            return QuickReplyOption.sanitizeList(chips);
        }

        return List.of();
    }

    private Optional<AgentOrderResponse> persistIdempotencyPayloadOrReplay(
            String idempotencyKey,
            String requestHash,
            Long purchaseOrderId,
            AgentOrderResponse responseToSave,
            boolean privilegedRead) {
        try {
            String payload = objectMapper.writeValueAsString(responseToSave);
            if (purchaseOrderId == null) {
                idempotencyService.save(idempotencyKey, requestHash, null, 200, payload);
                return Optional.empty();
            }
            boolean filled =
                    idempotencyService.saveResponsePayloadIfAbsent(
                            idempotencyKey, requestHash, payload);
            if (filled) {
                return Optional.empty();
            }
            Optional<IdempotencyKeyRecord> winner =
                    idempotencyService.findAndValidate(idempotencyKey, requestHash);
            if (winner.isPresent() && winner.get().getResponsePayload() != null) {
                return Optional.of(
                        replayExistingResponse(idempotencyKey, winner.get(), privilegedRead));
            }
            return Optional.empty();
        } catch (DataIntegrityViolationException e) {
            Optional<IdempotencyKeyRecord> winner =
                    idempotencyService.findAndValidate(idempotencyKey, requestHash);
            if (winner.isPresent()) {
                return Optional.of(
                        replayExistingResponse(idempotencyKey, winner.get(), privilegedRead));
            }
            throw e;
        } catch (JsonProcessingException e) {
            log.warn(
                    "Falha ao serializar replay idempotente para key={}",
                    sanitizeForLog(idempotencyKey),
                    e);
            return Optional.empty();
        }
    }

    private static String extractContent(ChatResponse response, String fallbackText) {
        if (response != null
                && response.getResult() != null
                && response.getResult().getOutput() != null
                && response.getResult().getOutput().getText() != null) {
            return response.getResult().getOutput().getText();
        }
        return fallbackText;
    }

    private static int extractPromptTokens(ChatResponse response) {
        if (response != null
                && response.getMetadata() != null
                && response.getMetadata().getUsage() != null) {
            Usage usage = response.getMetadata().getUsage();
            return usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
        }
        return 0;
    }

    private static int extractCompletionTokens(ChatResponse response) {
        if (response != null
                && response.getMetadata() != null
                && response.getMetadata().getUsage() != null) {
            Usage usage = response.getMetadata().getUsage();
            return usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;
        }
        return 0;
    }

    private static int availableInternalQuantityFromMaps(
            CatalogLookupService.CatalogItemSnapshot item,
            Map<Long, Integer> hardwareStockByItemId,
            Map<String, Integer> saasPoolByCapabilityKey) {
        if (item.category() == ItemCategory.HARDWARE
                || item.category() == ItemCategory.PERIPHERAL) {
            return item.id() != null ? hardwareStockByItemId.getOrDefault(item.id(), 0) : 0;
        }
        if (item.category() == ItemCategory.SAAS) {
            return item.capabilityKey() != null
                    ? saasPoolByCapabilityKey.getOrDefault(item.capabilityKey(), 0)
                    : 0;
        }
        return 0;
    }

    private static Optional<Integer> extractExplicitQuantity(String message) {
        Matcher matcher = EXPLICIT_QUANTITY_PATTERN.matcher(message);
        if (!matcher.find()) {
            return Optional.empty();
        }
        try {
            int qty = Integer.parseInt(matcher.group(1));
            return qty > 0 ? Optional.of(qty) : Optional.empty();
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    private static boolean containsNonNegatedWholeItemName(
            List<NormalizedClause> normalizedClauses, String normalizedItemName) {
        if (normalizedItemName.isEmpty() || normalizedClauses.isEmpty()) {
            return false;
        }
        for (NormalizedClause clause : normalizedClauses) {
            if (containsNonNegatedWholeItemNameInNormalizedClause(
                    clause.normalized(), normalizedItemName)) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsNonNegatedWholeItemNameInNormalizedClause(
            String normalizedClause, String normalizedItemName) {
        if (normalizedClause.isEmpty() || normalizedItemName.isEmpty()) {
            return false;
        }
        int itemLen = normalizedItemName.length();
        int fromIndex = 0;
        while (fromIndex <= normalizedClause.length() - itemLen) {
            int matchIndex = normalizedClause.indexOf(normalizedItemName, fromIndex);
            if (matchIndex < 0) {
                return false;
            }
            int endIndex = matchIndex + itemLen;
            boolean leftBoundaryOk =
                    matchIndex == 0
                            || !Character.isLetter(normalizedClause.codePointBefore(matchIndex));
            boolean rightBoundaryOk =
                    endIndex == normalizedClause.length()
                            || !Character.isLetter(normalizedClause.codePointAt(endIndex));
            if (leftBoundaryOk && rightBoundaryOk) {
                String beforeMatch = normalizedClause.substring(0, matchIndex);
                if (!isNegatedImmediatelyBeforeNormalized(beforeMatch)) {
                    return true;
                }
            }
            fromIndex = matchIndex + 1;
        }
        return false;
    }

    private static boolean isNegatedImmediatelyBefore(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return false;
        }
        return isNegatedImmediatelyBeforeNormalized(normalizeForMatching(prefix));
    }

    private static boolean isNegatedImmediatelyBeforeNormalized(String normalizedPrefix) {
        if (normalizedPrefix == null || normalizedPrefix.isBlank()) {
            return false;
        }
        return NEGATION_BEFORE_ITEM_PATTERN.matcher(normalizedPrefix).find();
    }

    private static String normalizeForMatching(String raw) {
        if (raw == null) {
            return "";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        String nfd = Normalizer.normalize(lower, Normalizer.Form.NFD);
        return COMBINING_MARKS.matcher(nfd).replaceAll("");
    }

    private AgentOrderResponse persistConversationTurnAfterCommittedOrder(
            UUID existingConversationId,
            String requester,
            String department,
            String userMessage,
            AgentOrderResponse response,
            Long purchaseOrderId) {
        if (conversationService == null) {
            return response;
        }
        try {
            return persistConversationTurnIfEnabled(
                    existingConversationId, requester, department, userMessage, response);
        } catch (ConflictException ex) {
            if (ConversationService.RULE_CONVERSATION_EXPIRED.equals(ex.getRuleTriggered())) {
                log.warn(
                        "Conversation expired mid-turn after PO commit; returning committed PO without appending message idempotencyKey={} conversationId={} poId={}",
                        sanitizeForLog(response.idempotencyKey()),
                        existingConversationId,
                        purchaseOrderId);
                return response.withConversationId(null);
            }
            throw ex;
        }
    }

    private AgentOrderResponse persistConversationTurnIfEnabled(
            UUID existingConversationId,
            String requester,
            String department,
            String userMessage,
            AgentOrderResponse response) {
        if (conversationService == null) {
            return response;
        }
        String structuredPayload = buildStructuredPayloadJson(response);
        UUID savedConversationId =
                conversationService.recordTurn(
                        existingConversationId,
                        requester,
                        department,
                        response.idempotencyKey(),
                        userMessage,
                        response.justification(),
                        response.responseMode(),
                        response.purchaseOrderId(),
                        structuredPayload,
                        response.promptTokens(),
                        response.completionTokens(),
                        response.estimatedCostUsd());
        return response.withConversationId(savedConversationId);
    }

    private void validateConfirmationPreviewIsLatest(
            UUID conversationId, String requester, AgentOrderConfirmRequest request) {
        AgentMessage latestAssistant =
                conversationService
                        .findLatestAssistantMessage(conversationId, requester)
                        .orElseThrow(
                                () ->
                                        new ConflictException(
                                                "Nenhuma prévia ativa encontrada para esta conversa. Solicite uma nova prévia antes de confirmar.",
                                                STALE_CONFIRMATION_PREVIEW_RULE));

        if (latestAssistant.getPurchaseOrderId() != null) {
            throw new ConflictException(
                    "A prévia de confirmação foi substituída por um pedido mais recente. Solicite uma nova prévia antes de confirmar.",
                    STALE_CONFIRMATION_PREVIEW_RULE);
        }
        String payload = latestAssistant.getStructuredPayload();
        if (payload == null || payload.isBlank()) {
            throw new ConflictException(
                    "A prévia de confirmação foi substituída por um turno mais recente. Solicite uma nova prévia antes de confirmar.",
                    STALE_CONFIRMATION_PREVIEW_RULE);
        }

        JsonNode root;
        OrderConfirmationPreview latestPreview;
        try {
            root = objectMapper.readTree(payload);
            JsonNode previewNode =
                    root != null && root.isObject() ? root.get("confirmationPreview") : null;
            if (previewNode == null || !previewNode.isObject()) {
                throw new ConflictException(
                        "A prévia de confirmação foi substituída por um turno mais recente. Solicite uma nova prévia antes de confirmar.",
                        STALE_CONFIRMATION_PREVIEW_RULE);
            }
            latestPreview = objectMapper.treeToValue(previewNode, OrderConfirmationPreview.class);
        } catch (JsonProcessingException e) {
            throw new ConflictException(
                    "Não foi possível validar a prévia ativa desta conversa. Solicite uma nova prévia antes de confirmar.",
                    STALE_CONFIRMATION_PREVIEW_RULE);
        }

        if (latestPreview == null || !matchesPreview(latestPreview, root, request)) {
            throw new ConflictException(
                    "A prévia de confirmação não corresponde ao turno mais recente da conversa. Solicite uma nova prévia antes de confirmar.",
                    STALE_CONFIRMATION_PREVIEW_RULE);
        }
    }

    private static boolean matchesPreview(
            OrderConfirmationPreview preview, JsonNode root, AgentOrderConfirmRequest request) {
        if (preview.itemName() == null
                || request.itemName() == null
                || !preview.itemName().trim().equalsIgnoreCase(request.itemName().trim())) {
            return false;
        }
        if (request.quantity() == null || preview.quantity() != request.quantity()) {
            return false;
        }
        if (!Objects.equals(preview.supplierId(), request.supplierId())) {
            return false;
        }
        if (preview.unitPrice() == null
                || request.expectedUnitPrice() == null
                || preview.unitPrice().compareTo(request.expectedUnitPrice()) != 0) {
            return false;
        }
        if (preview.totalAmount() == null
                || request.expectedTotalAmount() == null
                || preview.totalAmount().compareTo(request.expectedTotalAmount()) != 0) {
            return false;
        }
        if (!Objects.equals(preview.maxDeliveryDays(), request.maxDeliveryDays())) {
            return false;
        }
        String previewTeam =
                DepartmentScopeGuard.sanitizeBeneficiaryTeam(preview.beneficiaryTeam());
        if (previewTeam == null) {
            previewTeam =
                    DepartmentScopeGuard.sanitizeBeneficiaryTeam(
                            extractTextOrNull(root.get("beneficiaryTeam")));
        }
        String requestedTeam =
                DepartmentScopeGuard.sanitizeBeneficiaryTeam(request.beneficiaryTeam());
        if (!Objects.equals(normalizeTeam(previewTeam), normalizeTeam(requestedTeam))) {
            return false;
        }
        if (request.expectedExpenseType() != null
                && request.expectedExpenseType() != preview.expenseType()) {
            return false;
        }
        if (request.expectedApproverRole() != null
                && request.expectedApproverRole() != preview.expectedApproverRole()) {
            return false;
        }
        if (request.expectedPredictedStatus() != null
                && request.expectedPredictedStatus() != preview.predictedStatus()) {
            return false;
        }
        if (request.expectedDeliveryDays() != null
                && !Objects.equals(request.expectedDeliveryDays(), preview.deliveryDays())) {
            return false;
        }
        return true;
    }

    private static String normalizeTeam(String team) {
        return team == null ? null : team.trim().toLowerCase(Locale.ROOT);
    }

    private static String buildConfirmationSummaryText(OrderConfirmationPreview preview) {
        String approverLabel =
                preview.expectedApproverRole() != null
                        ? "Aprovação esperada: "
                                + formatApproverRolePtBr(preview.expectedApproverRole())
                        : "Autoaprovação esperada";
        return "Revise e confirme os dados do pedido antes do envio: "
                + preview.quantity()
                + "x "
                + preview.itemName()
                + (preview.supplierName() != null ? " via " + preview.supplierName() : "")
                + " — Total "
                + formatBrl(preview.totalAmount())
                + (preview.expenseType() != null ? " (" + preview.expenseType().name() + ")" : "")
                + ". "
                + approverLabel
                + ".";
    }

    private static String formatBrl(BigDecimal amount) {
        BigDecimal safeAmount = amount != null ? amount : BigDecimal.ZERO;
        NumberFormat formatter = NumberFormat.getCurrencyInstance(PT_BR);
        return formatter.format(safeAmount).replace('\u00A0', ' ');
    }

    private static String formatApproverRolePtBr(ApproverRole role) {
        if (role == null) {
            return "Autoaprovação";
        }
        return switch (role) {
            case IT_COORDINATOR -> "Coordenador de TI";
            case IT_MANAGER -> "Gestor de TI";
            case IT_DIRECTOR -> "Diretor de TI";
        };
    }

    private String buildStructuredPayloadJson(AgentOrderResponse response) {
        boolean hasCards =
                !response.quickReplies().isEmpty()
                        || !response.catalogOptions().isEmpty()
                        || !response.orderSummaries().isEmpty()
                        || !response.budgetSummaries().isEmpty()
                        || response.confirmationPreview() != null
                        || response.beneficiaryTeam() != null
                        || response.status() != null
                        || (response.ruleTriggered() != null
                                && !response.ruleTriggered().isBlank());
        if (!hasCards) {
            return null;
        }
        try {
            Map<String, Object> payload = new LinkedHashMap<>();
            if (response.status() != null) {
                payload.put("status", response.status().name());
            }
            if (response.ruleTriggered() != null && !response.ruleTriggered().isBlank()) {
                payload.put("ruleTriggered", response.ruleTriggered());
            }
            if (response.beneficiaryTeam() != null) {
                payload.put("beneficiaryTeam", response.beneficiaryTeam());
            }
            if (response.confirmationPreview() != null) {
                payload.put("confirmationPreview", response.confirmationPreview());
            }
            if (!response.quickReplies().isEmpty()) {
                payload.put("quickReplies", response.quickReplies());
            }
            if (!response.catalogOptions().isEmpty()) {
                payload.put("catalogOptions", response.catalogOptions());
            }
            if (!response.orderSummaries().isEmpty()) {
                payload.put("orderSummaries", response.orderSummaries());
            }
            if (!response.budgetSummaries().isEmpty()) {
                payload.put("budgetSummaries", response.budgetSummaries());
            }
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            log.warn(
                    "Falha ao serializar structured_payload para key={}",
                    sanitizeForLog(response.idempotencyKey()),
                    e);
            return null;
        }
    }

    private String resolveBeneficiaryTeamFromHistory(List<AgentMessage> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            AgentMessage msg = history.get(i);
            if (msg.getRole() != AgentMessageRole.ASSISTANT) {
                continue;
            }
            String payload = msg.getStructuredPayload();
            if (payload == null || payload.isBlank()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(payload);
                if (!root.isObject()) {
                    continue;
                }
                String direct = extractTextOrNull(root.get("beneficiaryTeam"));
                String sanitized = DepartmentScopeGuard.sanitizeBeneficiaryTeam(direct);
                if (sanitized != null) {
                    return sanitized;
                }
                JsonNode previewNode = root.get("confirmationPreview");
                if (previewNode != null && previewNode.isObject()) {
                    String previewTeam = extractTextOrNull(previewNode.get("beneficiaryTeam"));
                    String sanitizedPreview =
                            DepartmentScopeGuard.sanitizeBeneficiaryTeam(previewTeam);
                    if (sanitizedPreview != null) {
                        return sanitizedPreview;
                    }
                }
            } catch (JsonProcessingException e) {
                log.debug(
                        "Ignorando structured_payload invalido ao recuperar beneficiaryTeam id={}",
                        msg.getId());
            }
        }
        return null;
    }

    private static String extractTextOrNull(JsonNode node) {
        return node != null && node.isTextual() ? node.asText() : null;
    }

    private static List<Message> buildConversationMessages(
            List<AgentMessage> history, String currentUserPrompt) {
        List<Message> messages = new ArrayList<>();
        if (history != null) {
            for (AgentMessage msg : history) {
                String content = msg.getContent() != null ? msg.getContent() : "";
                if (msg.getRole() == AgentMessageRole.USER) {
                    messages.add(new UserMessage(sanitizeUntrustedProtocolMarkers(content)));
                } else if (msg.getRole() == AgentMessageRole.ASSISTANT) {
                    messages.add(new AssistantMessage(content));
                }
            }
        }
        messages.add(new UserMessage(currentUserPrompt));
        return messages;
    }

    private static String sanitizeForLog(String value) {
        return value == null ? "null" : value.replace('\r', '_').replace('\n', '_');
    }

    private AgentOrderResponse replayExistingResponse(
            String idempotencyKey, IdempotencyKeyRecord record, boolean privilegedRead) {
        AgentOrderResponse replayed = buildReplayResponse(idempotencyKey, record);
        return privilegedRead ? replayed : replayed.redactForOperational();
    }

    private AgentOrderResponse buildReplayResponse(
            String idempotencyKey, IdempotencyKeyRecord record) {
        AgentOrderResponse saved = null;
        if (record.getResponsePayload() != null) {
            try {
                saved =
                        objectMapper.readValue(
                                record.getResponsePayload(), AgentOrderResponse.class);
            } catch (JsonProcessingException e) {
                log.warn(
                        "Falha ao desserializar replay idempotente para key={}",
                        sanitizeForLog(idempotencyKey),
                        e);
            }
        }
        if (record.getPurchaseOrderId() != null) {
            Optional<PurchaseOrder> poOpt = orderRepository.findById(record.getPurchaseOrderId());
            if (poOpt.isPresent()) {
                PurchaseOrder po = poOpt.get();
                UUID savedConvId = saved != null ? saved.conversationId() : null;
                String savedBeneficiary =
                        po.getBeneficiaryTeam() != null
                                ? po.getBeneficiaryTeam()
                                : (saved != null ? saved.beneficiaryTeam() : null);
                return new AgentOrderResponse(
                        idempotencyKey,
                        savedConvId,
                        AgentResponseMode.TRANSACTION,
                        po.getId(),
                        po.getStatus(),
                        po.getExpenseType(),
                        po.getTotalAmount(),
                        po.getRequiredApproverRole(),
                        po.getRuleTriggered(),
                        savedBeneficiary,
                        po.getRejectionReason() != null
                                ? po.getRejectionReason()
                                : (saved != null ? saved.justification() : "Replay idempotente"),
                        saved != null ? saved.quickReplies() : List.of(),
                        saved != null ? saved.catalogOptions() : List.of(),
                        saved != null ? saved.orderSummaries() : List.of(),
                        saved != null ? saved.budgetSummaries() : List.of(),
                        0,
                        0,
                        BigDecimal.ZERO);
            }
        }
        if (saved != null) {
            return new AgentOrderResponse(
                    saved.idempotencyKey(),
                    saved.conversationId(),
                    saved.responseMode(),
                    saved.purchaseOrderId(),
                    saved.status(),
                    saved.expenseType(),
                    saved.totalAmount(),
                    saved.requiredApproverRole(),
                    saved.ruleTriggered(),
                    saved.beneficiaryTeam(),
                    saved.justification(),
                    saved.quickReplies(),
                    saved.catalogOptions(),
                    saved.orderSummaries(),
                    saved.budgetSummaries(),
                    saved.confirmationPreview(),
                    0,
                    0,
                    BigDecimal.ZERO);
        }
        if (record.getPurchaseOrderId() == null && record.getResponsePayload() == null) {
            return new AgentOrderResponse(
                    idempotencyKey,
                    AgentResponseMode.QUERY,
                    null,
                    null,
                    null,
                    BigDecimal.ZERO,
                    null,
                    "IDEMPOTENT_REPLAY",
                    "O conteúdo original desta resposta foi removido pela política de retenção ou exclusão LGPD.",
                    List.of(),
                    List.of(),
                    List.of(),
                    List.of(),
                    0,
                    0,
                    BigDecimal.ZERO);
        }
        return new AgentOrderResponse(
                idempotencyKey,
                AgentResponseMode.CLARIFICATION,
                record.getPurchaseOrderId(),
                OrderStatus.NEEDS_CLARIFICATION,
                null,
                BigDecimal.ZERO,
                null,
                "IDEMPOTENT_REPLAY",
                "Replay idempotente",
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                0,
                0,
                BigDecimal.ZERO);
    }

    private String loadSystemPrompt() {
        try {
            ClassPathResource resource = new ClassPathResource(SYSTEM_PROMPT_PATH);
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "Nao foi possivel carregar system prompt em " + SYSTEM_PROMPT_PATH, e);
        }
    }
}
