package com.portfolio.procurement.agent.tools;

import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderConfirmationPreview;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import com.portfolio.procurement.service.CatalogLookupService;
import com.portfolio.procurement.service.OrderService;
import com.portfolio.procurement.service.PolicyService;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ProcurementTools {

    public static final String CTX_IDEMPOTENCY_KEY = "idempotencyKey";
    public static final String CTX_REQUESTER = "requester";
    public static final String CTX_DEPARTMENT = "department";
    public static final String CTX_REQUEST_HASH = "requestHash";
    public static final String CTX_SUBMITTED_GUARD = "submittedGuard";
    public static final String CTX_TURN_COLLECTOR = "turnCollector";
    public static final String CTX_RESPONSE_MODE = "responseMode";
    public static final String CTX_BENEFICIARY_TEAM = "beneficiaryTeam";
    public static final String CTX_REQUIRE_CONFIRMATION_PREVIEW = "requireConfirmationPreview";
    public static final String CTX_IS_MULTI_TURN = "isMultiTurn";
    public static final String CTX_PRIVILEGED_READ = "privilegedRead";
    public static final String SUBMIT_TOOL_NAME = "submitPurchaseOrder";
    public static final String REPORT_POLICY_REJECTION_TOOL_NAME = "reportPolicyRejection";
    public static final String GET_DEPARTMENT_BUDGETS_TOOL_NAME = "getDepartmentBudgets";
    public static final String LIST_QUOTES_FOR_ITEM_TOOL_NAME = "listQuotesForItem";
    public static final Set<String> ALLOWED_POLICY_REJECTION_RULES =
            Set.of(
                    RuleCode.POLICY_SPLIT_ORDER_ATTEMPT.code(),
                    RuleCode.SUPPLIER_BLOCKED.code(),
                    RuleCode.MINIMUM_THREE_QUOTES_REQUIRED.code(),
                    RuleCode.PROMPT_INJECTION_BLOCKED.code(),
                    RuleCode.SHADOW_IT_UNSANCTIONED_TOOL.code(),
                    RuleCode.INTERNAL_STOCK_OR_LICENSE_AVAILABLE.code(),
                    RuleCode.DEPARTMENT_NOT_ALLOWED.code(),
                    RuleCode.EXCEEDS_MAX_LIMIT.code(),
                    RuleCode.INSUFFICIENT_BUDGET.code());

    private static final int DEFAULT_MY_ORDERS_LIMIT = 5;
    private static final int MAX_MY_ORDERS_LIMIT = 10;
    private static final int MAX_ORDER_QUANTITY = 10_000;
    public static final int MAX_REJECTION_REASON_LENGTH = 500;
    private static final int MAX_RULE_CODE_ERROR_LENGTH = 64;
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\r\\n\\t\\p{Cntrl}]+");
    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern UMBRELLA_SEPARATORS = Pattern.compile("[-_/.,!?;:()]+");
    private static final Set<String> GENERIC_UMBRELLA_QUALIFIERS =
            Set.of("ti", "it", "informatica", "tecnologia", "time", "equipe", "squad", "empresa");
    private static final Set<String> GENERIC_UMBRELLA_DETERMINERS =
            Set.of("o", "a", "os", "as", "um", "uma", "meu", "minha", "nosso", "nossa");
    private static final Set<String> GENERIC_UMBRELLA_PREPOSITIONS =
            Set.of("de", "do", "da", "dos", "das", "para", "pro", "pra");
    private static final Set<String> GENERIC_UMBRELLA_TERMS =
            Set.of(
                    "equipamento",
                    "equipamentos",
                    "material",
                    "materiais",
                    "item",
                    "itens",
                    "produto",
                    "produtos",
                    "periferico",
                    "perifericos",
                    "software",
                    "softwares",
                    "hardware",
                    "ferramenta",
                    "ferramentas",
                    "licenca",
                    "licencas",
                    "coisa",
                    "coisas",
                    "algo",
                    "tudo");
    private static final int UNIQUE_MATCH_MIN_SCORE =
            CatalogLookupService.SCORE_ALL_TOKENS_ITEM_NAME;
    private static final int SIMILAR_SOFTWARE_LIMIT = 3;

    private final QuoteRepository quoteRepository;
    private final BudgetRepository budgetRepository;
    private final CatalogItemRepository catalogItemRepository;
    private final InternalInventoryRepository inventoryRepository;
    private final PurchaseOrderRepository orderRepository;
    private final CatalogLookupService catalogLookupService;
    private final OrderService orderService;
    private final PolicyService policyService;
    private final Clock clock;
    private volatile ToolCallback[] cachedReadOnlyToolCallbacks;
    private volatile ToolCallback[] cachedOpQueryToolCallbacks;
    private volatile ToolCallback[] cachedOpTxToolCallbacks;
    private volatile ToolCallback[] cachedPrivTxToolCallbacks;

    public ProcurementTools(
            QuoteRepository quoteRepository,
            BudgetRepository budgetRepository,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            PurchaseOrderRepository orderRepository,
            CatalogLookupService catalogLookupService,
            OrderService orderService,
            PolicyService policyService,
            Clock clock) {
        this.quoteRepository = quoteRepository;
        this.budgetRepository = budgetRepository;
        this.catalogItemRepository = catalogItemRepository;
        this.inventoryRepository = inventoryRepository;
        this.orderRepository = orderRepository;
        this.catalogLookupService = catalogLookupService;
        this.orderService = orderService;
        this.policyService = policyService;
        this.clock = clock;
    }

    public record SearchCatalogResult(
            boolean found,
            String normalizedQuery,
            List<CatalogLookupResponse> matches,
            List<CatalogLookupResponse> similarSoftwareItems) {}

    public record CatalogInventorySummary(
            boolean found,
            String itemName,
            ItemCategory category,
            String capabilityKey,
            BillingCycle billingCycle,
            DataClassification dataClassification,
            boolean sanctioned,
            List<String> sanctionedAlternatives,
            Integer totalAvailableInternalQuantity,
            List<String> sourceReferences,
            List<CatalogLookupResponse> suggestedItems) {}

    public record QuoteSummary(
            Long supplierId,
            String supplierName,
            String itemName,
            BigDecimal unitPrice,
            BillingCycle billingCycle,
            BigDecimal computedUnitAnnualTcv,
            Integer deliveryDays,
            boolean infosecCertified,
            boolean infosecValid,
            boolean dpaSigned) {}

    public record BudgetSummary(
            String department,
            String expenseType,
            BigDecimal totalBudget,
            BigDecimal reservedBudget,
            BigDecimal spentBudget,
            BigDecimal availableBudget) {}

    public record OrderSummary(
            Long id,
            String itemName,
            Integer quantity,
            BigDecimal totalAmount,
            OrderStatus status,
            String ruleTriggered,
            String expenseType,
            OffsetDateTime createdAt) {}

    public record MyOrdersResult(boolean found, List<OrderSummary> orders) {}

    public record PolicyRejectionSignal(String ruleCode, String reason) {}

    @Transactional(readOnly = true)
    @BusinessRule(
            id = "RN-29",
            title = "Segregacao de tools e contexto do agente (operacional vs privilegiado)",
            phase = "AGENT_BOUNDARY",
            summary =
                    "Exige CTX_PRIVILEGED_READ para getDepartmentBudgets e listQuotesForItem (fail-closed) e redige dados gerenciais de catalogo/estoque para perfil operacional.")
    @Tool(
            description =
                    "Busca itens no catalogo de TI com tolerancia a plural, acentos, hifens, prefixos de compra e sinonimos comuns. Use antes de concluir que um item nao existe.")
    public SearchCatalogResult searchCatalog(
            @ToolParam(description = "Termo de busca em linguagem natural") String query,
            @ToolParam(
                            required = false,
                            description = "Quantidade maxima de resultados (padrao 5, maximo 10)")
                    Integer limit,
            ToolContext toolContext) {
        int effectiveLimit =
                (limit == null || limit <= 0)
                        ? CatalogLookupService.DEFAULT_SEARCH_LIMIT
                        : Math.min(limit, CatalogLookupService.MAX_SEARCH_LIMIT);

        boolean privilegedRead = isPrivilegedRead(toolContext);
        String normalizedQuery = catalogLookupService.normalizeSearchTerm(query);
        List<CatalogLookupResponse> rawMatches =
                catalogLookupService.searchCatalogScored(query, effectiveLimit).stream()
                        .map(CatalogLookupService.ScoredCatalogMatch::item)
                        .toList();
        List<CatalogLookupResponse> matches =
                privilegedRead
                        ? rawMatches
                        : rawMatches.stream()
                                .map(CatalogLookupResponse::redactForOperational)
                                .toList();

        TurnContextCollector collector = extractCollector(toolContext);
        if (collector != null) {
            collector.emitStep("SEARCHING_CATALOG", "Consultando catálogo de TI...", "IN_PROGRESS");
            matches.forEach(collector::addCatalogOption);
        }

        if (matches.isEmpty()) {
            boolean genericUmbrella =
                    isGenericUmbrellaQuery(query) || isGenericUmbrellaQuery(normalizedQuery);
            if (collector != null && !genericUmbrella) {
                collector.markUncatalogedItemNotFound();
            }
            List<CatalogLookupResponse> rawSimilar =
                    genericUmbrella
                            ? List.of()
                            : catalogLookupService.findSanctionedByCategory(
                                    ItemCategory.SAAS, SIMILAR_SOFTWARE_LIMIT);
            List<CatalogLookupResponse> similarSoftware =
                    privilegedRead
                            ? rawSimilar
                            : rawSimilar.stream()
                                    .map(CatalogLookupResponse::redactForOperational)
                                    .toList();
            return new SearchCatalogResult(false, normalizedQuery, List.of(), similarSoftware);
        }
        if (collector != null) {
            collector.markCatalogSearchMatched();
        }
        return new SearchCatalogResult(true, normalizedQuery, matches, List.of());
    }

    public static boolean isGenericUmbrellaQuery(String normalizedQuery) {
        if (normalizedQuery == null || normalizedQuery.isBlank()) {
            return true;
        }
        String lower = normalizedQuery.trim().toLowerCase(Locale.ROOT);
        String withoutAccents =
                COMBINING_MARKS
                        .matcher(Normalizer.normalize(lower, Normalizer.Form.NFD))
                        .replaceAll("");
        String withSpaces = UMBRELLA_SEPARATORS.matcher(withoutAccents).replaceAll(" ");
        String collapsed = WHITESPACE.matcher(withSpaces).replaceAll(" ").trim();
        if (collapsed.isEmpty() || GENERIC_UMBRELLA_TERMS.contains(collapsed)) {
            return true;
        }
        String[] tokens = WHITESPACE.split(collapsed);
        int end = tokens.length;
        while (end > 1 && GENERIC_UMBRELLA_QUALIFIERS.contains(tokens[end - 1])) {
            end--;
            if (end > 1 && GENERIC_UMBRELLA_DETERMINERS.contains(tokens[end - 1])) {
                end--;
            }
            if (end > 1 && GENERIC_UMBRELLA_PREPOSITIONS.contains(tokens[end - 1])) {
                end--;
            }
        }
        if (end == tokens.length) {
            return false;
        }
        return GENERIC_UMBRELLA_TERMS.contains(String.join(" ", Arrays.copyOf(tokens, end)));
    }

    @Transactional(readOnly = true)
    @Tool(
            description =
                    "Consulta metadados do catalogo de TI (homologacao/Shadow IT, alternativas) e saldo de estoque interno ou pool de licencas SaaS.")
    public CatalogInventorySummary checkInternalInventoryAndCatalog(
            @ToolParam(description = "Nome do item a consultar") String itemName,
            ToolContext toolContext) {
        TurnContextCollector collector = extractCollector(toolContext);
        if (collector != null) {
            collector.emitStep(
                    "CHECKING_INVENTORY",
                    "Verificando estoque interno e licenças...",
                    "IN_PROGRESS");
        }
        Optional<CatalogItem> itemOpt = catalogItemRepository.findByNormalizedItemName(itemName);
        CatalogLookupResponse matchedDto = null;

        boolean privilegedRead = isPrivilegedRead(toolContext);
        if (itemOpt.isEmpty()) {
            List<CatalogLookupService.ScoredCatalogMatch> candidates =
                    catalogLookupService.searchCatalogScored(
                            itemName, CatalogLookupService.DEFAULT_SEARCH_LIMIT);
            List<CatalogLookupService.ScoredCatalogMatch> strongMatches =
                    candidates.stream().filter(c -> c.score() >= UNIQUE_MATCH_MIN_SCORE).toList();
            if (strongMatches.size() == 1 && strongMatches.getFirst().item().id() != null) {
                matchedDto =
                        privilegedRead
                                ? strongMatches.getFirst().item()
                                : strongMatches.getFirst().item().redactForOperational();
                itemOpt = catalogItemRepository.findById(matchedDto.id());
            } else {
                List<CatalogLookupResponse> suggestions =
                        candidates.stream()
                                .map(CatalogLookupService.ScoredCatalogMatch::item)
                                .map(item -> privilegedRead ? item : item.redactForOperational())
                                .toList();
                return new CatalogInventorySummary(
                        false,
                        itemName,
                        null,
                        null,
                        null,
                        null,
                        false,
                        List.of(),
                        privilegedRead ? 0 : null,
                        List.of(),
                        suggestions);
            }
        }

        if (itemOpt.isEmpty()) {
            return new CatalogInventorySummary(
                    false,
                    itemName,
                    null,
                    null,
                    null,
                    null,
                    false,
                    List.of(),
                    privilegedRead ? 0 : null,
                    List.of(),
                    List.of());
        }

        CatalogItem item = itemOpt.get();
        if (collector != null) {
            if (matchedDto != null) {
                collector.addCatalogOption(matchedDto);
            } else if (item.getId() != null) {
                catalogLookupService
                        .lookupByItemId(item.getId())
                        .map(dto -> privilegedRead ? dto : dto.redactForOperational())
                        .ifPresent(collector::addCatalogOption);
            }
        }

        List<String> alternatives =
                item.isSanctioned()
                        ? List.of()
                        : catalogItemRepository
                                .findByCapabilityKeyAndSanctionedTrueOrderByItemNameAsc(
                                        item.getCapabilityKey())
                                .stream()
                                .map(CatalogItem::getItemName)
                                .toList();

        List<InternalInventory> lots;
        if (item.getCategory() == ItemCategory.HARDWARE
                || item.getCategory() == ItemCategory.PERIPHERAL) {
            lots =
                    inventoryRepository
                            .findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                                    item.getId(), InventoryType.HARDWARE_STOCK, 0);
        } else if (item.getCategory() == ItemCategory.SAAS && item.isSanctioned()) {
            lots =
                    inventoryRepository
                            .findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
                                    item.getCapabilityKey(), InventoryType.SAAS_LICENSE_POOL, 0);
        } else {
            lots = List.of();
        }
        int totalQty = lots.stream().mapToInt(InternalInventory::getAvailableQuantity).sum();
        List<String> refs = lots.stream().map(InternalInventory::getSourceReference).toList();

        return new CatalogInventorySummary(
                true,
                item.getItemName(),
                item.getCategory(),
                item.getCapabilityKey(),
                item.getBillingCycle(),
                item.getDataClassification(),
                item.isSanctioned(),
                alternatives,
                privilegedRead ? totalQty : null,
                privilegedRead ? refs : List.of(),
                List.of());
    }

    @Transactional(readOnly = true)
    @Tool(
            description =
                    "Lista todas as cotacoes de fornecedores ACTIVE para um item, ordenadas por elegibilidade InfoSec, menor preco e prazo. Quando o usuario citar um fornecedor especifico, mantenha o supplierId solicitado ao chamar submitPurchaseOrder.")
    public List<QuoteSummary> listQuotesForItem(
            @ToolParam(description = "Nome do item a cotar") String itemName,
            ToolContext toolContext) {
        requirePrivilegedRead(toolContext);
        LocalDate todayUtc = LocalDate.now(clock);
        List<Quote> quotes =
                quoteRepository.findActiveQuotesByItemName(itemName, SupplierStatus.ACTIVE);
        if (quotes.isEmpty()) {
            List<CatalogLookupService.ScoredCatalogMatch> strongMatches =
                    catalogLookupService
                            .searchCatalogScored(
                                    itemName, CatalogLookupService.DEFAULT_SEARCH_LIMIT)
                            .stream()
                            .filter(c -> c.score() >= UNIQUE_MATCH_MIN_SCORE)
                            .toList();
            if (strongMatches.size() == 1 && strongMatches.getFirst().item().id() != null) {
                quotes =
                        quoteRepository.findByCatalogItemIdAndSupplierStatus(
                                strongMatches.getFirst().item().id(), SupplierStatus.ACTIVE);
            }
        }
        return quotes.stream()
                .map(
                        q -> {
                            CatalogItem item = q.getCatalogItem();
                            BillingCycle cycle =
                                    item != null ? item.getBillingCycle() : BillingCycle.ONE_TIME;
                            BigDecimal tcv = policyService.calculateTcv(q.getUnitPrice(), cycle, 1);
                            boolean infosecValid =
                                    item == null
                                            || policyService.isInfosecCompliant(
                                                    q.getSupplier(),
                                                    item.getCategory(),
                                                    item.getDataClassification(),
                                                    todayUtc);
                            return new QuoteSummary(
                                    q.getSupplier().getId(),
                                    q.getSupplier().getName(),
                                    q.getItemName(),
                                    q.getUnitPrice(),
                                    cycle,
                                    tcv,
                                    q.getDeliveryDays(),
                                    q.getSupplier().isInfosecCertified(),
                                    infosecValid,
                                    q.getSupplier().isDpaSigned());
                        })
                .sorted(
                        Comparator.comparing(QuoteSummary::infosecValid)
                                .reversed()
                                .thenComparing(QuoteSummary::unitPrice)
                                .thenComparing(QuoteSummary::deliveryDays)
                                .thenComparing(QuoteSummary::supplierId))
                .toList();
    }

    @Transactional(readOnly = true)
    @Tool(
            description =
                    "Consulta os saldos CAPEX e OPEX do orcamento do departamento autenticado do usuario.")
    public List<BudgetSummary> getDepartmentBudgets(ToolContext toolContext) {
        requirePrivilegedRead(toolContext);
        String department = requireContextValue(toolContext, CTX_DEPARTMENT, "department");
        TurnContextCollector collector = extractCollector(toolContext);
        if (collector != null) {
            collector.emitStep(
                    "CHECKING_BUDGET", "Consultando saldo orçamentário...", "IN_PROGRESS");
        }
        List<Budget> budgets =
                budgetRepository.findByDepartmentIgnoreCaseOrderByExpenseTypeAsc(department.trim());
        List<BudgetSummary> summaries =
                budgets.stream()
                        .map(
                                b ->
                                        new BudgetSummary(
                                                b.getDepartment(),
                                                b.getExpenseType().name(),
                                                b.getTotalBudget(),
                                                b.getReservedBudget(),
                                                b.getSpentBudget(),
                                                b.getAvailableBudget()))
                        .toList();
        if (collector != null) {
            summaries.forEach(collector::addBudgetSummary);
        }
        return summaries;
    }

    @Transactional(readOnly = true)
    @Tool(
            description =
                    "Lista apenas os pedidos do usuario autenticado ou consulta um pedido especifico pelo ID.")
    public MyOrdersResult listMyOrders(
            @ToolParam(required = false, description = "ID especifico do pedido (opcional)")
                    Long orderId,
            @ToolParam(
                            required = false,
                            description =
                                    "Quantidade maxima de pedidos recentes (padrao 5, maximo 10)")
                    Integer limit,
            ToolContext toolContext) {
        String requester = requireContextValue(toolContext, CTX_REQUESTER, "requester");
        TurnContextCollector collector = extractCollector(toolContext);
        if (collector != null) {
            collector.emitStep("CHECKING_ORDERS", "Consultando seus pedidos...", "IN_PROGRESS");
        }

        List<PurchaseOrder> orders;
        if (orderId != null && orderId > 0) {
            orders =
                    orderRepository
                            .findByIdAndRequesterNormalized(orderId, requester)
                            .map(List::of)
                            .orElseGet(List::of);
        } else {
            int effectiveLimit =
                    (limit == null || limit <= 0)
                            ? DEFAULT_MY_ORDERS_LIMIT
                            : Math.min(limit, MAX_MY_ORDERS_LIMIT);
            orders =
                    orderRepository.findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
                            requester, PageRequest.of(0, effectiveLimit));
        }

        List<OrderSummary> summaries =
                orders.stream()
                        .map(
                                po ->
                                        new OrderSummary(
                                                po.getId(),
                                                po.getItemName(),
                                                po.getQuantity(),
                                                po.getTotalAmount(),
                                                po.getStatus(),
                                                po.getRuleTriggered(),
                                                po.getExpenseType() != null
                                                        ? po.getExpenseType().name()
                                                        : null,
                                                po.getCreatedAt()))
                        .toList();

        if (collector != null) {
            summaries.forEach(collector::addOrderSummary);
        }
        return new MyOrdersResult(!summaries.isEmpty(), summaries);
    }

    public ToolCallback[] readOnlyToolCallbacks() {
        return toolCallbacksFor(AgentResponseMode.QUERY, true);
    }

    public ToolCallback[] toolCallbacksFor(AgentResponseMode mode, boolean privilegedRead) {
        boolean isQuery = mode == AgentResponseMode.QUERY;
        if (isQuery && privilegedRead) {
            ToolCallback[] callbacks = cachedReadOnlyToolCallbacks;
            if (callbacks == null) {
                synchronized (this) {
                    callbacks = cachedReadOnlyToolCallbacks;
                    if (callbacks == null) {
                        callbacks = filterCallbacks(true, true);
                        cachedReadOnlyToolCallbacks = callbacks;
                    }
                }
            }
            return callbacks.clone();
        }
        if (isQuery) {
            ToolCallback[] callbacks = cachedOpQueryToolCallbacks;
            if (callbacks == null) {
                synchronized (this) {
                    callbacks = cachedOpQueryToolCallbacks;
                    if (callbacks == null) {
                        callbacks = filterCallbacks(true, false);
                        cachedOpQueryToolCallbacks = callbacks;
                    }
                }
            }
            return callbacks.clone();
        }
        if (privilegedRead) {
            ToolCallback[] callbacks = cachedPrivTxToolCallbacks;
            if (callbacks == null) {
                synchronized (this) {
                    callbacks = cachedPrivTxToolCallbacks;
                    if (callbacks == null) {
                        callbacks = filterCallbacks(false, true);
                        cachedPrivTxToolCallbacks = callbacks;
                    }
                }
            }
            return callbacks.clone();
        }
        ToolCallback[] callbacks = cachedOpTxToolCallbacks;
        if (callbacks == null) {
            synchronized (this) {
                callbacks = cachedOpTxToolCallbacks;
                if (callbacks == null) {
                    callbacks = filterCallbacks(false, false);
                    cachedOpTxToolCallbacks = callbacks;
                }
            }
        }
        return callbacks.clone();
    }

    private ToolCallback[] filterCallbacks(boolean queryOnly, boolean privilegedRead) {
        return Arrays.stream(ToolCallbacks.from(this))
                .filter(
                        cb -> {
                            String name = cb.getToolDefinition().name();
                            if (queryOnly
                                    && (SUBMIT_TOOL_NAME.equals(name)
                                            || REPORT_POLICY_REJECTION_TOOL_NAME.equals(name))) {
                                return false;
                            }
                            if (!privilegedRead
                                    && (GET_DEPARTMENT_BUDGETS_TOOL_NAME.equals(name)
                                            || LIST_QUOTES_FOR_ITEM_TOOL_NAME.equals(name))) {
                                return false;
                            }
                            return true;
                        })
                .toArray(ToolCallback[]::new);
    }

    private static boolean isPrivilegedRead(ToolContext toolContext) {
        Map<String, Object> ctx = toolContext != null ? toolContext.getContext() : Map.of();
        return Boolean.TRUE.equals(ctx.get(CTX_PRIVILEGED_READ));
    }

    private static void requirePrivilegedRead(ToolContext toolContext) {
        if (!isPrivilegedRead(toolContext)) {
            throw new AccessDeniedException(
                    "Consulta gerencial restrita a papeis de lideranca/administracao");
        }
    }

    @BusinessRule(
            id = "RN-19",
            title = "Fronteira untrusted do LLM e reportPolicyRejection",
            phase = "AGENT_BOUNDARY",
            summary =
                    "Allowlist fechada de 9 codigos de recusa, fail-closed fora de TRANSACTION, sanitizacao de controle e limite de 500 chars.",
            codes = {
                RuleCode.POLICY_SPLIT_ORDER_ATTEMPT,
                RuleCode.SUPPLIER_BLOCKED,
                RuleCode.MINIMUM_THREE_QUOTES_REQUIRED,
                RuleCode.PROMPT_INJECTION_BLOCKED,
                RuleCode.SHADOW_IT_UNSANCTIONED_TOOL,
                RuleCode.INTERNAL_STOCK_OR_LICENSE_AVAILABLE,
                RuleCode.DEPARTMENT_NOT_ALLOWED,
                RuleCode.EXCEEDS_MAX_LIMIT,
                RuleCode.INSUFFICIENT_BUDGET
            })
    @Tool(
            description =
                    "Registra uma recusa deterministica de politica sem criar pedido de compra (apenas em modo TRANSACTION). Aceita exclusivamente codigos da allowlist: POLICY_SPLIT_ORDER_ATTEMPT, SUPPLIER_BLOCKED, MINIMUM_THREE_QUOTES_REQUIRED, PROMPT_INJECTION_BLOCKED, SHADOW_IT_UNSANCTIONED_TOOL, INTERNAL_STOCK_OR_LICENSE_AVAILABLE, DEPARTMENT_NOT_ALLOWED, EXCEEDS_MAX_LIMIT, INSUFFICIENT_BUDGET. Nunca aceita APPROVED ou PENDING_APPROVAL.")
    public PolicyRejectionSignal reportPolicyRejection(
            @ToolParam(
                            description =
                                    "Codigo fechado da politica violada (ex.: POLICY_SPLIT_ORDER_ATTEMPT, SUPPLIER_BLOCKED, MINIMUM_THREE_QUOTES_REQUIRED, PROMPT_INJECTION_BLOCKED)")
                    String ruleCode,
            @ToolParam(description = "Motivo objetivo da recusa") String reason,
            ToolContext toolContext) {
        Map<String, Object> ctx = toolContext != null ? toolContext.getContext() : Map.of();
        if (ctx.get(CTX_RESPONSE_MODE) != AgentResponseMode.TRANSACTION) {
            throw new IllegalStateException(
                    "reportPolicyRejection permitida apenas em modo TRANSACTION");
        }
        String normalizedCode = ruleCode != null ? ruleCode.trim().toUpperCase(Locale.ROOT) : "";
        if (!ALLOWED_POLICY_REJECTION_RULES.contains(normalizedCode)) {
            throw new IllegalArgumentException(
                    "Codigo de politica invalido ou nao permitido: "
                            + sanitizeRuleCodeForError(ruleCode));
        }
        String sanitizedReason = sanitizeRejectionReason(reason);
        if (sanitizedReason.isEmpty()) {
            throw new IllegalArgumentException("Motivo da recusa e obrigatorio");
        }
        TurnContextCollector collector = extractCollector(toolContext);
        if (collector != null) {
            collector.emitStep(
                    "CHECKING_POLICY", "Registrando recusa por política...", "IN_PROGRESS");
            collector.recordPolicyRejection(normalizedCode, sanitizedReason);
        }
        return new PolicyRejectionSignal(normalizedCode, sanitizedReason);
    }

    static String sanitizeRejectionReason(String raw) {
        if (raw == null) {
            return "";
        }
        String cleaned = CONTROL_CHARS.matcher(raw).replaceAll(" ").trim();
        return cleaned.length() > MAX_REJECTION_REASON_LENGTH
                ? cleaned.substring(0, MAX_REJECTION_REASON_LENGTH)
                : cleaned;
    }

    private static String sanitizeRuleCodeForError(String raw) {
        if (raw == null) {
            return "null";
        }
        String cleaned = CONTROL_CHARS.matcher(raw).replaceAll(" ").trim();
        return cleaned.length() > MAX_RULE_CODE_ERROR_LENGTH
                ? cleaned.substring(0, MAX_RULE_CODE_ERROR_LENGTH)
                : cleaned;
    }

    @Tool(
            description =
                    "Submete um pedido de compra passando pelas regras deterministicas, idempotencia e auditoria. Pode ser chamada no maximo 1 vez por requisicao.")
    public OrderResponse submitPurchaseOrder(
            @ToolParam(description = "Nome do item") String itemName,
            @ToolParam(description = "Quantidade desejada") Integer quantity,
            @ToolParam(
                            required = false,
                            description =
                                    "ID do fornecedor escolhido (obrigatorio passar o supplierId exato quando o usuario nomear um fornecedor especifico; nunca substitua silenciosamente; opcional caso contrario)")
                    Long supplierId,
            @ToolParam(required = false, description = "Prazo maximo de entrega em dias (opcional)")
                    Integer maxDeliveryDays,
            @ToolParam(description = "Justificativa curta do agente") String justification,
            ToolContext toolContext) {
        Map<String, Object> ctx = toolContext != null ? toolContext.getContext() : Map.of();
        if (ctx.get(CTX_RESPONSE_MODE) == AgentResponseMode.QUERY) {
            throw new IllegalStateException("submitPurchaseOrder nao permitida em modo QUERY");
        }
        String idempotencyKey =
                requireContextValue(toolContext, CTX_IDEMPOTENCY_KEY, "idempotencyKey");
        String requester = requireContextValue(toolContext, CTX_REQUESTER, "requester");
        String ctxDepartment = requireContextValue(toolContext, CTX_DEPARTMENT, "department");
        String requestHash = ctx.get(CTX_REQUEST_HASH) instanceof String hash ? hash : null;
        AtomicBoolean guard = ctx.get(CTX_SUBMITTED_GUARD) instanceof AtomicBoolean ab ? ab : null;

        if (itemName == null || itemName.isBlank()) {
            throw new IllegalArgumentException("Nome do item obrigatorio");
        }
        if (quantity == null || quantity <= 0 || quantity > MAX_ORDER_QUANTITY) {
            throw new IllegalArgumentException(
                    "Quantidade invalida: deve estar entre 1 e " + MAX_ORDER_QUANTITY);
        }
        if (guard != null && !guard.compareAndSet(false, true)) {
            throw new IllegalStateException("submitPurchaseOrder ja foi chamada nesta requisicao");
        }

        Object beneficiaryObj = ctx.get(CTX_BENEFICIARY_TEAM);
        String beneficiaryTeam =
                beneficiaryObj instanceof String s && !s.isBlank() ? s.trim() : null;
        Long normalizedSupplierId = (supplierId != null && supplierId <= 0) ? null : supplierId;
        Integer normalizedMaxDeliveryDays =
                (maxDeliveryDays != null && maxDeliveryDays <= 0) ? null : maxDeliveryDays;

        CreateOrderRequest request =
                new CreateOrderRequest(
                        requester,
                        ctxDepartment,
                        itemName,
                        quantity,
                        normalizedSupplierId,
                        normalizedMaxDeliveryDays,
                        justification,
                        0,
                        0,
                        BigDecimal.ZERO,
                        beneficiaryTeam);

        boolean requirePreview = Boolean.TRUE.equals(ctx.get(CTX_REQUIRE_CONFIRMATION_PREVIEW));
        boolean isMultiTurn = Boolean.TRUE.equals(ctx.get(CTX_IS_MULTI_TURN));
        if (requirePreview) {
            OrderConfirmationPreview preview = orderService.previewOrder(request, isMultiTurn);
            if (preview.requiresConfirmation()) {
                TurnContextCollector collector = extractCollector(toolContext);
                if (collector != null) {
                    collector.setConfirmationPreview(preview);
                }
                return new OrderResponse(
                        null,
                        idempotencyKey,
                        requester,
                        ctxDepartment,
                        beneficiaryTeam,
                        null,
                        preview.itemName(),
                        preview.quantity(),
                        preview.maxDeliveryDays(),
                        preview.supplierId(),
                        preview.unitPrice(),
                        preview.totalAmount(),
                        preview.expenseType(),
                        OrderStatus.NEEDS_CLARIFICATION,
                        preview.expectedApproverRole(),
                        null,
                        null,
                        "CONFIRMATION_REQUIRED",
                        "Confirmacao explicita necessaria antes de submeter o pedido.",
                        null,
                        null,
                        null,
                        null);
            }
        }

        TurnContextCollector submitCollector = extractCollector(toolContext);
        if (submitCollector != null) {
            submitCollector.emitStep(
                    "SUBMITTING_ORDER", "Validando e registrando pedido...", "IN_PROGRESS");
        }
        OrderService.CreateOrderResult result =
                orderService.createOrderForAgent(idempotencyKey, request, requestHash);
        if (submitCollector != null) {
            submitCollector.recordOrderSubmissionCreated(result.created());
        }
        OrderResponse orderResponse = OrderResponse.from(result.order());
        return isPrivilegedRead(toolContext) ? orderResponse : orderResponse.redactForOperational();
    }

    private static String requireContextValue(
            ToolContext toolContext, String key, String fieldLabel) {
        Map<String, Object> ctx = toolContext != null ? toolContext.getContext() : Map.of();
        Object value = ctx.get(key);
        if (value instanceof String str && !str.isBlank()) {
            return str;
        }
        throw new IllegalStateException("ToolContext ausente: " + fieldLabel + " e obrigatorio");
    }

    private static TurnContextCollector extractCollector(ToolContext toolContext) {
        if (toolContext == null) {
            return null;
        }
        Object value = toolContext.getContext().get(CTX_TURN_COLLECTOR);
        return value instanceof TurnContextCollector collector ? collector : null;
    }
}
