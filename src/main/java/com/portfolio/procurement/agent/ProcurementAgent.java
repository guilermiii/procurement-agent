package com.portfolio.procurement.agent;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.agent.tools.TurnContextCollector;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.service.AuditService;
import com.portfolio.procurement.service.IdempotencyService;
import com.portfolio.procurement.service.OrderService;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

@Component
public final class ProcurementAgent {

    private static final Logger log = LoggerFactory.getLogger(ProcurementAgent.class);
    private static final String SYSTEM_PROMPT_PATH = "prompts/procurement-system.md";
    private static final Pattern EXPLICIT_QUANTITY_PATTERN =
            Pattern.compile(
                    "\\b(?:comprar|compre|adquirir|assinar|pedir|solicitar)\\s+(\\d+)\\b",
                    Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    private final ChatClient chatClient;
    private final ProcurementTools procurementTools;
    private final CostTracker costTracker;
    private final AuditService auditService;
    private final PurchaseOrderRepository orderRepository;
    private final IdempotencyService idempotencyService;
    private final CatalogItemRepository catalogItemRepository;
    private final InternalInventoryRepository inventoryRepository;
    private final OrderService orderService;
    private final ObjectMapper objectMapper;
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
                objectMapper);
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
                objectMapper);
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
            ObjectMapper objectMapper) {
        this.chatClient = chatClientBuilder.build();
        this.procurementTools = procurementTools;
        this.costTracker = costTracker;
        this.auditService = auditService;
        this.orderRepository = orderRepository;
        this.idempotencyService = idempotencyService;
        this.catalogItemRepository = catalogItemRepository;
        this.inventoryRepository = inventoryRepository;
        this.orderService = orderService;
        this.objectMapper = objectMapper;
        this.systemPrompt = loadSystemPrompt();
    }

    public AgentOrderResponse handleRequest(
            String idempotencyKey, String requester, String message) {
        return handleRequest(idempotencyKey, requester, "TI", message);
    }

    public AgentOrderResponse handleRequest(
            String idempotencyKey, String requester, String department, String message) {
        String effectiveDepartment =
                department != null && !department.isBlank() ? department.trim() : "TI";
        String requestHash =
                idempotencyService.computeAgentHash(requester, effectiveDepartment, message);

        // Idempotencia na entrada: evita gasto duplicado de tokens e preserva 409 Conflict
        Optional<IdempotencyKeyRecord> existing =
                idempotencyService.findAndValidate(idempotencyKey, requestHash);
        if (existing.isPresent()) {
            return replayExistingResponse(idempotencyKey, existing.get());
        }

        TurnContextCollector turnCollector = new TurnContextCollector();
        Map<String, Object> toolContext =
                Map.of(
                        ProcurementTools.CTX_IDEMPOTENCY_KEY,
                        idempotencyKey,
                        ProcurementTools.CTX_REQUESTER,
                        requester.trim(),
                        ProcurementTools.CTX_DEPARTMENT,
                        effectiveDepartment,
                        ProcurementTools.CTX_REQUEST_HASH,
                        requestHash,
                        ProcurementTools.CTX_SUBMITTED_GUARD,
                        new AtomicBoolean(false),
                        ProcurementTools.CTX_TURN_COLLECTOR,
                        turnCollector);

        String userPrompt = "pedido: " + message;

        ChatResponse response =
                chatClient
                        .prompt()
                        .system(systemPrompt)
                        .user(userPrompt)
                        .tools(procurementTools)
                        .toolContext(toolContext)
                        .call()
                        .chatResponse();

        String content =
                (response != null
                                && response.getResult() != null
                                && response.getResult().getOutput() != null)
                        ? response.getResult().getOutput().getText()
                        : "Dados insuficientes para processar o pedido.";

        int promptTokens = 0;
        int completionTokens = 0;
        if (response != null
                && response.getMetadata() != null
                && response.getMetadata().getUsage() != null) {
            Usage usage = response.getMetadata().getUsage();
            promptTokens = usage.getPromptTokens() != null ? usage.getPromptTokens() : 0;
            completionTokens =
                    usage.getCompletionTokens() != null ? usage.getCompletionTokens() : 0;
        }
        BigDecimal cost = costTracker.estimateAndRecordCostUsd(promptTokens, completionTokens);

        // Fonte unica de verdade: deriva status/valores exclusivamente da entidade PurchaseOrder
        // persistida
        Optional<PurchaseOrder> createdOrder = orderRepository.findByIdempotencyKey(idempotencyKey);
        if (createdOrder.isEmpty()
                && catalogItemRepository != null
                && orderService != null
                && !message.isBlank()) {
            List<CatalogItem> allCatalogItems = catalogItemRepository.findAll();
            // Fallback deterministico para Shadow IT com limite de palavra para evitar falsos
            // positivos por substring
            Optional<CatalogItem> unsanctionedItem =
                    allCatalogItems.stream()
                            .filter(item -> !item.isSanctioned())
                            .filter(
                                    item ->
                                            item.getItemName() != null
                                                    && containsWholeItemName(
                                                            message, item.getItemName()))
                            .findFirst();
            if (unsanctionedItem.isPresent()) {
                CatalogItem shadowItem = unsanctionedItem.get();
                CreateOrderRequest fallbackOrder =
                        new CreateOrderRequest(
                                requester.trim(),
                                effectiveDepartment,
                                shadowItem.getItemName(),
                                1,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null);
                PurchaseOrder po =
                        orderService
                                .createOrder(idempotencyKey, fallbackOrder, requestHash)
                                .order();
                createdOrder = Optional.of(po);
                log.info(
                        "Deterministic Shadow IT fallback triggered idempotencyKey={} item={} poId={}",
                        sanitizeForLog(idempotencyKey),
                        sanitizeForLog(shadowItem.getItemName()),
                        po.getId());
            } else if (inventoryRepository != null && "TI".equalsIgnoreCase(effectiveDepartment)) {
                // Fallback deterministico para estoque interno / pool SaaS quando o LLM recusa
                // apenas em texto sem submeter a PO via tool
                Optional<Integer> explicitQty = extractExplicitQuantity(message);
                if (explicitQty.isPresent()) {
                    int requestedQty = explicitQty.get();
                    Optional<CatalogItem> inStockItem =
                            allCatalogItems.stream()
                                    .filter(CatalogItem::isSanctioned)
                                    .filter(
                                            item ->
                                                    item.getItemName() != null
                                                            && containsWholeItemName(
                                                                    message, item.getItemName()))
                                    .filter(item -> availableInternalQuantity(item) >= requestedQty)
                                    .findFirst();
                    if (inStockItem.isPresent()) {
                        CatalogItem stockItem = inStockItem.get();
                        CreateOrderRequest fallbackOrder =
                                new CreateOrderRequest(
                                        requester.trim(),
                                        effectiveDepartment,
                                        stockItem.getItemName(),
                                        requestedQty,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null,
                                        null);
                        PurchaseOrder po =
                                orderService
                                        .createOrder(idempotencyKey, fallbackOrder, requestHash)
                                        .order();
                        createdOrder = Optional.of(po);
                        log.info(
                                "Deterministic internal inventory fallback triggered idempotencyKey={} item={} qty={} poId={}",
                                sanitizeForLog(idempotencyKey),
                                sanitizeForLog(stockItem.getItemName()),
                                requestedQty,
                                po.getId());
                    }
                }
            }
        }
        if (createdOrder.isPresent()) {
            PurchaseOrder po = createdOrder.get();
            AgentOrderResponse agentResponse =
                    new AgentOrderResponse(
                            idempotencyKey,
                            po.getId(),
                            po.getStatus(),
                            po.getExpenseType(),
                            po.getTotalAmount(),
                            po.getRequiredApproverRole(),
                            po.getRuleTriggered(),
                            po.getRejectionReason() != null ? po.getRejectionReason() : content,
                            promptTokens,
                            completionTokens,
                            cost);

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

            log.info(
                    "Agent handled idempotencyKey={} poId={} status={} tokens={}/{} cost={}",
                    sanitizeForLog(idempotencyKey),
                    po.getId(),
                    po.getStatus().name(),
                    promptTokens,
                    completionTokens,
                    cost);
            return agentResponse;
        }

        // Sem PO persistido: agente nunca pode retornar APPROVED ou PENDING_APPROVAL (permite
        // REJECTED ou NEEDS_CLARIFICATION)
        boolean explicitReject =
                content != null
                        && content.toUpperCase()
                                .matches("(?s).*\\b(STATUS|DECIS[AÃ]O)\\b\\W*REJECTED\\b.*");
        OrderStatus fallbackStatus =
                explicitReject ? OrderStatus.REJECTED : OrderStatus.NEEDS_CLARIFICATION;
        String fallbackRule = explicitReject ? "AGENT_REJECTED" : "NEEDS_CLARIFICATION";

        AgentOrderResponse clarifyResponse =
                new AgentOrderResponse(
                        idempotencyKey,
                        null,
                        fallbackStatus,
                        null,
                        BigDecimal.ZERO,
                        null,
                        fallbackRule,
                        content,
                        promptTokens,
                        completionTokens,
                        cost);

        try {
            String payload = objectMapper.writeValueAsString(clarifyResponse);
            idempotencyService.save(idempotencyKey, requestHash, null, 200, payload);
        } catch (DataIntegrityViolationException e) {
            Optional<IdempotencyKeyRecord> winner =
                    idempotencyService.findAndValidate(idempotencyKey, requestHash);
            if (winner.isPresent()) {
                return replayExistingResponse(idempotencyKey, winner.get());
            }
            throw e;
        } catch (JsonProcessingException e) {
            log.warn(
                    "Falha ao serializar replay NEEDS_CLARIFICATION para key={}",
                    sanitizeForLog(idempotencyKey),
                    e);
        }

        auditService.record(
                null,
                requester.trim(),
                null,
                fallbackStatus.name(),
                fallbackRule,
                content,
                promptTokens,
                completionTokens,
                cost);

        log.info(
                "Agent handled idempotencyKey={} status={} tokens={}/{} cost={}",
                sanitizeForLog(idempotencyKey),
                fallbackStatus.name(),
                promptTokens,
                completionTokens,
                cost);
        return clarifyResponse;
    }

    private int availableInternalQuantity(CatalogItem catalogItem) {
        List<InternalInventory> lots;
        if (catalogItem.getCategory() == ItemCategory.HARDWARE
                || catalogItem.getCategory() == ItemCategory.PERIPHERAL) {
            lots =
                    inventoryRepository
                            .findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                                    catalogItem.getId(), InventoryType.HARDWARE_STOCK, 0);
        } else if (catalogItem.getCategory() == ItemCategory.SAAS) {
            lots =
                    inventoryRepository
                            .findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
                                    catalogItem.getCapabilityKey(),
                                    InventoryType.SAAS_LICENSE_POOL,
                                    0);
        } else {
            return 0;
        }
        return lots.stream().mapToInt(InternalInventory::getAvailableQuantity).sum();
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

    private static boolean containsWholeItemName(String message, String itemName) {
        String cleanItem = itemName.trim();
        if (cleanItem.isEmpty()) {
            return false;
        }
        Pattern pattern =
                Pattern.compile(
                        "(?<!\\p{L})" + Pattern.quote(cleanItem) + "(?!\\p{L})",
                        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        return pattern.matcher(message).find();
    }

    private static String sanitizeForLog(String value) {
        return value == null ? "null" : value.replace('\r', '_').replace('\n', '_');
    }

    private AgentOrderResponse replayExistingResponse(
            String idempotencyKey, IdempotencyKeyRecord record) {
        if (record.getPurchaseOrderId() != null) {
            Optional<PurchaseOrder> poOpt = orderRepository.findById(record.getPurchaseOrderId());
            if (poOpt.isPresent()) {
                PurchaseOrder po = poOpt.get();
                return new AgentOrderResponse(
                        idempotencyKey,
                        po.getId(),
                        po.getStatus(),
                        po.getExpenseType(),
                        po.getTotalAmount(),
                        po.getRequiredApproverRole(),
                        po.getRuleTriggered(),
                        po.getRejectionReason() != null
                                ? po.getRejectionReason()
                                : "Replay idempotente",
                        0,
                        0,
                        BigDecimal.ZERO);
            }
        }
        if (record.getResponsePayload() != null) {
            try {
                AgentOrderResponse saved =
                        objectMapper.readValue(
                                record.getResponsePayload(), AgentOrderResponse.class);
                return new AgentOrderResponse(
                        saved.idempotencyKey(),
                        saved.purchaseOrderId(),
                        saved.status(),
                        saved.expenseType(),
                        saved.totalAmount(),
                        saved.requiredApproverRole(),
                        saved.ruleTriggered(),
                        saved.justification(),
                        0,
                        0,
                        BigDecimal.ZERO);
            } catch (JsonProcessingException e) {
                log.warn(
                        "Falha ao desserializar replay idempotente para key={}",
                        sanitizeForLog(idempotencyKey),
                        e);
            }
        }
        return new AgentOrderResponse(
                idempotencyKey,
                record.getPurchaseOrderId(),
                OrderStatus.NEEDS_CLARIFICATION,
                null,
                BigDecimal.ZERO,
                null,
                "IDEMPOTENT_REPLAY",
                "Replay idempotente",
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
