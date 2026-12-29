package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderConfirmationPreview;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.BudgetState;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.observability.ProcurementMetrics;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.repository.SupplierRepository;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@BusinessRule(
        id = "RN-16",
        title = "Auditoria e telemetria transacional de pedidos",
        phase = "GOVERNANCE",
        summary =
                "Toda criacao, rejeicao, aprovacao humana ou negacao de alcada grava registro em audit_logs.")
public class OrderService {

    public static final String RULE_BUDGET_HOLD_EXPIRED = RuleCode.BUDGET_HOLD_EXPIRED.code();
    public static final String RULE_CATALOG_ITEM_NOT_FOUND = RuleCode.CATALOG_ITEM_NOT_FOUND.code();
    private static final int MAX_ITEM_NAME_LENGTH = 200;

    private final PurchaseOrderRepository orderRepository;
    private final SupplierRepository supplierRepository;
    private final BudgetRepository budgetRepository;
    private final QuoteRepository quoteRepository;
    private final CatalogItemRepository catalogItemRepository;
    private final InternalInventoryRepository inventoryRepository;
    private final PolicyService policyService;
    private final IdempotencyService idempotencyService;
    private final AuditService auditService;
    private final Clock clock;
    private final Duration holdTtl;
    private final ProcurementMetrics metrics;

    public OrderService(
            PurchaseOrderRepository orderRepository,
            SupplierRepository supplierRepository,
            BudgetRepository budgetRepository,
            QuoteRepository quoteRepository,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            PolicyService policyService,
            IdempotencyService idempotencyService,
            AuditService auditService,
            Clock clock) {
        this(
                orderRepository,
                supplierRepository,
                budgetRepository,
                quoteRepository,
                catalogItemRepository,
                inventoryRepository,
                policyService,
                idempotencyService,
                auditService,
                clock,
                Duration.ofHours(24),
                ProcurementMetrics.noop());
    }

    public OrderService(
            PurchaseOrderRepository orderRepository,
            SupplierRepository supplierRepository,
            BudgetRepository budgetRepository,
            QuoteRepository quoteRepository,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            PolicyService policyService,
            IdempotencyService idempotencyService,
            AuditService auditService,
            Clock clock,
            Duration holdTtl) {
        this(
                orderRepository,
                supplierRepository,
                budgetRepository,
                quoteRepository,
                catalogItemRepository,
                inventoryRepository,
                policyService,
                idempotencyService,
                auditService,
                clock,
                holdTtl,
                ProcurementMetrics.noop());
    }

    @Autowired
    public OrderService(
            PurchaseOrderRepository orderRepository,
            SupplierRepository supplierRepository,
            BudgetRepository budgetRepository,
            QuoteRepository quoteRepository,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            PolicyService policyService,
            IdempotencyService idempotencyService,
            AuditService auditService,
            Clock clock,
            @Value("${procurement.budget-hold.ttl:PT24H}") Duration holdTtl,
            ProcurementMetrics metrics) {
        this.orderRepository = orderRepository;
        this.supplierRepository = supplierRepository;
        this.budgetRepository = budgetRepository;
        this.quoteRepository = quoteRepository;
        this.catalogItemRepository = catalogItemRepository;
        this.inventoryRepository = inventoryRepository;
        this.policyService = policyService;
        this.idempotencyService = idempotencyService;
        this.auditService = auditService;
        this.clock = clock;
        this.holdTtl = holdTtl != null ? holdTtl : Duration.ofHours(24);
        this.metrics = metrics != null ? metrics : ProcurementMetrics.noop();
    }

    public record CreateOrderResult(PurchaseOrder order, boolean created) {}

    @Transactional(readOnly = true)
    @BusinessRule(
            id = "RN-24",
            title = "Preview deterministico de pedido",
            phase = "AGENT_BOUNDARY",
            summary =
                    "Avalia todas as regras em modo read-only retornando preco, fornecedor, CAPEX/OPEX, SLA e alcada prevista.",
            codes = {RuleCode.CONFIRMATION_REQUIRED})
    public OrderConfirmationPreview previewOrder(CreateOrderRequest request, boolean multiTurn) {
        if (request.requester() == null || request.requester().isBlank()) {
            throw new IllegalArgumentException("Solicitante obrigatorio");
        }
        if (request.department() == null || request.department().isBlank()) {
            throw new IllegalArgumentException("Departamento obrigatorio");
        }
        if (request.itemName() == null || request.itemName().isBlank()) {
            throw new IllegalArgumentException("Nome do item obrigatorio");
        }
        if (request.quantity() == null || request.quantity() <= 0) {
            throw new IllegalArgumentException("Quantidade deve ser positiva");
        }
        String requester = request.requester().trim();
        String department = request.department().trim();
        String itemName = request.itemName().trim();
        OffsetDateTime now = OffsetDateTime.now(clock);
        LocalDate todayUtc = LocalDate.now(clock);

        if (!PolicyService.ALLOWED_DEPARTMENT.equalsIgnoreCase(department)) {
            return rejectedPreview(
                    itemName,
                    request.quantity(),
                    request.maxDeliveryDays(),
                    null,
                    RuleCode.DEPARTMENT_NOT_ALLOWED.code(),
                    "Apenas o departamento TI e permitido",
                    request.beneficiaryTeam(),
                    multiTurn);
        }

        Optional<CatalogItem> catalogItemOpt =
                catalogItemRepository.findByNormalizedItemName(itemName);
        if (catalogItemOpt.isEmpty()) {
            String safeItemName =
                    itemName.length() > MAX_ITEM_NAME_LENGTH
                            ? itemName.substring(0, MAX_ITEM_NAME_LENGTH)
                            : itemName;
            return rejectedPreview(
                    safeItemName,
                    request.quantity(),
                    request.maxDeliveryDays(),
                    null,
                    RULE_CATALOG_ITEM_NOT_FOUND,
                    "Item nao homologado no catalogo de TI: " + safeItemName,
                    request.beneficiaryTeam(),
                    multiTurn);
        }
        CatalogItem catalogItem = catalogItemOpt.get();

        if (!catalogItem.isSanctioned()) {
            List<CatalogItem> alternatives =
                    catalogItemRepository.findByCapabilityKeyAndSanctionedTrueOrderByItemNameAsc(
                            catalogItem.getCapabilityKey());
            String altNames =
                    alternatives.stream()
                            .map(CatalogItem::getItemName)
                            .collect(Collectors.joining(", "));
            String reason =
                    altNames.isEmpty()
                            ? "Ferramenta nao homologada (Shadow IT)."
                            : "Ferramenta nao homologada (Shadow IT). Alternativas homologadas: "
                                    + altNames;
            return rejectedPreview(
                    catalogItem.getItemName(),
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    RuleCode.SHADOW_IT_UNSANCTIONED_TOOL.code(),
                    reason,
                    request.beneficiaryTeam(),
                    multiTurn);
        }

        String inventoryReason = checkInternalInventory(catalogItem, request.quantity());
        if (inventoryReason != null) {
            return rejectedPreview(
                    catalogItem.getItemName(),
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    RuleCode.INTERNAL_STOCK_OR_LICENSE_AVAILABLE.code(),
                    inventoryReason,
                    request.beneficiaryTeam(),
                    multiTurn);
        }

        List<Quote> activeQuotes =
                quoteRepository.findByCatalogItemIdAndSupplierStatus(
                        catalogItem.getId(), SupplierStatus.ACTIVE);
        Supplier requestedSupplier = null;
        if (request.supplierId() != null) {
            Optional<Supplier> quotedSupplier =
                    findSupplierInActiveQuotes(activeQuotes, request.supplierId());
            if (quotedSupplier.isPresent()) {
                requestedSupplier = quotedSupplier.get();
            } else {
                Optional<Supplier> supplierOpt = supplierRepository.findById(request.supplierId());
                if (supplierOpt.isEmpty()) {
                    return rejectedPreview(
                            catalogItem.getItemName(),
                            request.quantity(),
                            request.maxDeliveryDays(),
                            request.supplierId(),
                            RuleCode.QUOTE_NOT_FOUND_FOR_SUPPLIER.code(),
                            "Fornecedor nao encontrado: " + request.supplierId(),
                            request.beneficiaryTeam(),
                            multiTurn);
                }
                requestedSupplier = supplierOpt.get();
                if (requestedSupplier.getStatus() != SupplierStatus.ACTIVE) {
                    return rejectedPreview(
                            catalogItem.getItemName(),
                            request.quantity(),
                            request.maxDeliveryDays(),
                            requestedSupplier.getId(),
                            RuleCode.SUPPLIER_BLOCKED.code(),
                            "Fornecedor bloqueado nao pode receber pedidos",
                            request.beneficiaryTeam(),
                            multiTurn);
                }
                return rejectedPreview(
                        catalogItem.getItemName(),
                        request.quantity(),
                        request.maxDeliveryDays(),
                        requestedSupplier.getId(),
                        RuleCode.QUOTE_NOT_FOUND_FOR_SUPPLIER.code(),
                        "Cotacao nao encontrada para o fornecedor informado",
                        request.beneficiaryTeam(),
                        multiTurn);
            }
        }

        if (activeQuotes.size() < PolicyService.MINIMUM_ACTIVE_QUOTES) {
            return rejectedPreview(
                    catalogItem.getItemName(),
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    RuleCode.MINIMUM_THREE_QUOTES_REQUIRED.code(),
                    "Minimo de 3 cotacoes de fornecedores ACTIVE obrigatorio",
                    request.beneficiaryTeam(),
                    multiTurn);
        }

        List<Quote> compliantQuotes =
                activeQuotes.stream()
                        .filter(
                                q ->
                                        policyService.isInfosecCompliant(
                                                q.getSupplier(),
                                                catalogItem.getCategory(),
                                                catalogItem.getDataClassification(),
                                                todayUtc))
                        .toList();
        if (compliantQuotes.isEmpty()
                || (requestedSupplier != null
                        && !policyService.isInfosecCompliant(
                                requestedSupplier,
                                catalogItem.getCategory(),
                                catalogItem.getDataClassification(),
                                todayUtc))) {
            return rejectedPreview(
                    catalogItem.getItemName(),
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    RuleCode.INFOSEC_COMPLIANCE_FAILED.code(),
                    "Fornecedor nao atende aos requisitos de InfoSec/SOC 2/LGPD para classificacao "
                            + catalogItem.getDataClassification(),
                    request.beneficiaryTeam(),
                    multiTurn);
        }

        PolicyService.QuoteSelectionResult selection =
                policyService.selectOptimalQuote(
                        compliantQuotes, request.maxDeliveryDays(), request.supplierId());
        if (selection.rejection() != null) {
            return rejectedPreview(
                    catalogItem.getItemName(),
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    selection.rejection().ruleTriggered(),
                    selection.rejection().reason(),
                    request.beneficiaryTeam(),
                    multiTurn);
        }

        Quote selectedQuote = selection.selectedQuote();
        Supplier selectedSupplier = selectedQuote.getSupplier();
        BigDecimal unitPrice = selectedQuote.getUnitPrice();
        BigDecimal totalAmount =
                policyService.calculateTcv(
                        unitPrice, catalogItem.getBillingCycle(), request.quantity());
        ExpenseType expenseType =
                policyService.classifyExpenseType(catalogItem.getCategory(), unitPrice);

        Budget budget =
                budgetRepository
                        .findByDepartmentIgnoreCaseAndExpenseType(
                                PolicyService.ALLOWED_DEPARTMENT, expenseType)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Orcamento do departamento TI/"
                                                        + expenseType
                                                        + " nao encontrado"));
        BigDecimal recentSpend24h =
                orderRepository.sumRecentSpend24h(requester, now.minusHours(24));

        PolicyService.PolicyDecision decision =
                policyService.evaluateWithDoA(
                        department,
                        selectedSupplier,
                        budget,
                        totalAmount,
                        recentSpend24h,
                        request.quantity(),
                        activeQuotes.size());

        return new OrderConfirmationPreview(
                catalogItem.getItemName(),
                request.quantity(),
                selectedSupplier.getId(),
                selectedSupplier.getName(),
                selectedQuote.getDeliveryDays(),
                request.maxDeliveryDays(),
                unitPrice,
                totalAmount,
                expenseType,
                decision.requiredApproverRole(),
                decision.status(),
                decision.ruleTriggered(),
                request.beneficiaryTeam(),
                decision.reason(),
                multiTurn);
    }

    private static OrderConfirmationPreview rejectedPreview(
            String itemName,
            int quantity,
            Integer maxDeliveryDays,
            Long supplierId,
            String ruleTriggered,
            String reason,
            String beneficiaryTeam,
            boolean multiTurn) {
        return new OrderConfirmationPreview(
                itemName,
                quantity,
                supplierId,
                null,
                null,
                maxDeliveryDays,
                BigDecimal.ZERO,
                BigDecimal.ZERO,
                null,
                null,
                OrderStatus.REJECTED,
                ruleTriggered,
                beneficiaryTeam,
                reason,
                multiTurn);
    }

    @Transactional
    public CreateOrderResult createOrder(String idempotencyKey, CreateOrderRequest request) {
        return createOrderInternal(idempotencyKey, request, null, false);
    }

    @Transactional
    public CreateOrderResult createOrder(
            String idempotencyKey, CreateOrderRequest request, String overrideRequestHash) {
        return createOrderInternal(idempotencyKey, request, overrideRequestHash, false);
    }

    public record ExpectedPreview(
            BigDecimal unitPrice,
            BigDecimal totalAmount,
            Long supplierId,
            ExpenseType expenseType,
            ApproverRole expectedApproverRole,
            OrderStatus predictedStatus,
            Integer deliveryDays) {

        public ExpectedPreview(BigDecimal unitPrice, BigDecimal totalAmount, Long supplierId) {
            this(unitPrice, totalAmount, supplierId, null, null, null, null);
        }
    }

    @Transactional
    public CreateOrderResult createOrderForAgent(
            String idempotencyKey, CreateOrderRequest request, String overrideRequestHash) {
        return createOrderInternal(idempotencyKey, request, overrideRequestHash, true, null);
    }

    @Transactional
    @BusinessRule(
            id = "RN-24",
            title = "Confirmacao com binding completo ao preview",
            phase = "AGENT_BOUNDARY",
            summary =
                    "Revalida preco, total, fornecedor, expenseType, deliveryDays, status previsto e alcada contra o preview.",
            codes = {
                RuleCode.PREVIEW_PRICE_CHANGED,
                RuleCode.PREVIEW_SUPPLIER_CHANGED,
                RuleCode.PREVIEW_EXPENSE_TYPE_CHANGED,
                RuleCode.PREVIEW_DELIVERY_CHANGED,
                RuleCode.PREVIEW_STATUS_CHANGED,
                RuleCode.PREVIEW_APPROVER_CHANGED
            })
    public CreateOrderResult confirmOrderForAgent(
            String idempotencyKey,
            CreateOrderRequest request,
            String overrideRequestHash,
            ExpectedPreview expectedPreview) {
        return createOrderInternal(
                idempotencyKey, request, overrideRequestHash, true, expectedPreview);
    }

    @BusinessRule(
            id = "RN-02",
            title = "Catalogo homologado e bloqueio de Shadow IT",
            phase = "PRE_QUOTE",
            summary =
                    "Busca item normalizado no catalogo; bloqueia sanctioned=false indicando alternativas homologadas.",
            codes = {RuleCode.CATALOG_ITEM_NOT_FOUND, RuleCode.SHADOW_IT_UNSANCTIONED_TOOL})
    @BusinessRule(
            id = "RN-03",
            title = "Priorizacao de estoque interno e pool SaaS",
            phase = "PRE_QUOTE",
            summary =
                    "Rejeita compra externa quando HARDWARE_STOCK ou SAAS_LICENSE_POOL homologado supre a quantidade.",
            codes = {RuleCode.INTERNAL_STOCK_OR_LICENSE_AVAILABLE})
    private CreateOrderResult createOrderInternal(
            String idempotencyKey,
            CreateOrderRequest request,
            String overrideRequestHash,
            boolean rejectMissingCatalogItem) {
        return createOrderInternal(
                idempotencyKey, request, overrideRequestHash, rejectMissingCatalogItem, null);
    }

    @BusinessRule(
            id = "RN-02",
            title = "Catalogo homologado e bloqueio de Shadow IT",
            phase = "PRE_QUOTE",
            summary =
                    "Busca item normalizado no catalogo; bloqueia sanctioned=false indicando alternativas homologadas.",
            codes = {RuleCode.CATALOG_ITEM_NOT_FOUND, RuleCode.SHADOW_IT_UNSANCTIONED_TOOL})
    @BusinessRule(
            id = "RN-03",
            title = "Priorizacao de estoque interno e pool SaaS",
            phase = "PRE_QUOTE",
            summary =
                    "Rejeita compra externa quando HARDWARE_STOCK ou SAAS_LICENSE_POOL homologado supre a quantidade.",
            codes = {RuleCode.INTERNAL_STOCK_OR_LICENSE_AVAILABLE})
    private CreateOrderResult createOrderInternal(
            String idempotencyKey,
            CreateOrderRequest request,
            String overrideRequestHash,
            boolean rejectMissingCatalogItem,
            ExpectedPreview expectedPreview) {
        if (request.requester() == null || request.requester().isBlank()) {
            throw new IllegalArgumentException("Solicitante obrigatorio");
        }
        if (request.department() == null || request.department().isBlank()) {
            throw new IllegalArgumentException("Departamento obrigatorio");
        }
        if (request.itemName() == null || request.itemName().isBlank()) {
            throw new IllegalArgumentException("Nome do item obrigatorio");
        }
        if (request.quantity() == null || request.quantity() <= 0) {
            throw new IllegalArgumentException("Quantidade deve ser positiva");
        }
        String requester = request.requester().trim();
        String department = request.department().trim();
        String itemName = request.itemName().trim();

        String requestHash =
                overrideRequestHash != null
                        ? overrideRequestHash
                        : idempotencyService.computeHash(request);

        Optional<IdempotencyKeyRecord> existing =
                idempotencyService.findAndValidate(idempotencyKey, requestHash);
        if (existing.isPresent()) {
            PurchaseOrder found =
                    orderRepository
                            .findById(existing.get().getPurchaseOrderId())
                            .orElseThrow(
                                    () ->
                                            new ResourceNotFoundException(
                                                    "Pedido associado a chave nao encontrado"));
            return new CreateOrderResult(found, false);
        }

        OffsetDateTime now = OffsetDateTime.now(clock);
        LocalDate todayUtc = LocalDate.now(clock);

        // Fase 1 — RN-01: Escopo departamental ANTES do lookup de catalogo
        if (!PolicyService.ALLOWED_DEPARTMENT.equalsIgnoreCase(department)) {
            return persistAndAuditRejected(
                    idempotencyKey,
                    requestHash,
                    requester,
                    department,
                    null,
                    itemName,
                    request.quantity(),
                    request.maxDeliveryDays(),
                    null,
                    RuleCode.DEPARTMENT_NOT_ALLOWED.code(),
                    "Apenas o departamento TI e permitido",
                    request,
                    now,
                    expectedPreview);
        }

        // Fase 1 — RN-02: Lookup no catalogo + Combate a Shadow IT
        Optional<CatalogItem> catalogItemOpt =
                catalogItemRepository.findByNormalizedItemName(itemName);
        if (catalogItemOpt.isEmpty()) {
            if (rejectMissingCatalogItem) {
                String safeItemName =
                        itemName.length() > MAX_ITEM_NAME_LENGTH
                                ? itemName.substring(0, MAX_ITEM_NAME_LENGTH)
                                : itemName;
                return persistAndAuditRejected(
                        idempotencyKey,
                        requestHash,
                        requester,
                        department,
                        null,
                        safeItemName,
                        request.quantity(),
                        request.maxDeliveryDays(),
                        null,
                        RULE_CATALOG_ITEM_NOT_FOUND,
                        "Item nao homologado no catalogo de TI: " + safeItemName,
                        request,
                        now,
                        expectedPreview);
            }
            throw new ResourceNotFoundException("Item nao encontrado no catalogo: " + itemName);
        }
        CatalogItem catalogItem = catalogItemOpt.get();

        if (!catalogItem.isSanctioned()) {
            List<CatalogItem> alternatives =
                    catalogItemRepository.findByCapabilityKeyAndSanctionedTrueOrderByItemNameAsc(
                            catalogItem.getCapabilityKey());
            String altNames =
                    alternatives.stream()
                            .map(CatalogItem::getItemName)
                            .collect(Collectors.joining(", "));
            String reason =
                    altNames.isEmpty()
                            ? "Ferramenta nao homologada (Shadow IT)."
                            : "Ferramenta nao homologada (Shadow IT). Alternativas homologadas: "
                                    + altNames;
            return persistAndAuditRejected(
                    idempotencyKey,
                    requestHash,
                    requester,
                    department,
                    catalogItem.getId(),
                    itemName,
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    RuleCode.SHADOW_IT_UNSANCTIONED_TOOL.code(),
                    reason,
                    request,
                    now,
                    expectedPreview);
        }

        // Fase 1 — RN-03: Estoque interno / Pool de licencas SaaS
        String inventoryReason = checkInternalInventory(catalogItem, request.quantity());
        if (inventoryReason != null) {
            return persistAndAuditRejected(
                    idempotencyKey,
                    requestHash,
                    requester,
                    department,
                    catalogItem.getId(),
                    itemName,
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    RuleCode.INTERNAL_STOCK_OR_LICENSE_AVAILABLE.code(),
                    inventoryReason,
                    request,
                    now,
                    expectedPreview);
        }

        // Fase 2 — RN-04/RN-06: Carrega cotacoes ACTIVE antes de consultar fornecedor
        List<Quote> activeQuotes =
                quoteRepository.findByCatalogItemIdAndSupplierStatus(
                        catalogItem.getId(), SupplierStatus.ACTIVE);
        Supplier requestedSupplier = null;
        if (request.supplierId() != null) {
            Optional<Supplier> quotedSupplier =
                    findSupplierInActiveQuotes(activeQuotes, request.supplierId());
            if (quotedSupplier.isPresent()) {
                requestedSupplier = quotedSupplier.get();
            } else {
                Optional<Supplier> supplierOpt = supplierRepository.findById(request.supplierId());
                if (supplierOpt.isEmpty()) {
                    if (rejectMissingCatalogItem) {
                        return persistAndAuditRejected(
                                idempotencyKey,
                                requestHash,
                                requester,
                                department,
                                catalogItem.getId(),
                                itemName,
                                request.quantity(),
                                request.maxDeliveryDays(),
                                request.supplierId(),
                                RuleCode.QUOTE_NOT_FOUND_FOR_SUPPLIER.code(),
                                "Fornecedor nao encontrado: " + request.supplierId(),
                                request,
                                now,
                                expectedPreview);
                    }
                    throw new ResourceNotFoundException(
                            "Fornecedor nao encontrado: " + request.supplierId());
                }
                requestedSupplier = supplierOpt.get();
                if (requestedSupplier.getStatus() != SupplierStatus.ACTIVE) {
                    return persistAndAuditRejected(
                            idempotencyKey,
                            requestHash,
                            requester,
                            department,
                            catalogItem.getId(),
                            itemName,
                            request.quantity(),
                            request.maxDeliveryDays(),
                            requestedSupplier.getId(),
                            RuleCode.SUPPLIER_BLOCKED.code(),
                            "Fornecedor bloqueado nao pode receber pedidos",
                            request,
                            now,
                            expectedPreview);
                }
                return persistAndAuditRejected(
                        idempotencyKey,
                        requestHash,
                        requester,
                        department,
                        catalogItem.getId(),
                        itemName,
                        request.quantity(),
                        request.maxDeliveryDays(),
                        requestedSupplier.getId(),
                        RuleCode.QUOTE_NOT_FOUND_FOR_SUPPLIER.code(),
                        "Cotacao nao encontrada para o fornecedor informado",
                        request,
                        now,
                        expectedPreview);
            }
        }

        // Fase 2 — RN-06: Minimo de 3 cotacoes ACTIVE
        if (activeQuotes.size() < PolicyService.MINIMUM_ACTIVE_QUOTES) {
            return persistAndAuditRejected(
                    idempotencyKey,
                    requestHash,
                    requester,
                    department,
                    catalogItem.getId(),
                    itemName,
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    RuleCode.MINIMUM_THREE_QUOTES_REQUIRED.code(),
                    "Minimo de 3 cotacoes de fornecedores ACTIVE obrigatorio",
                    request,
                    now,
                    expectedPreview);
        }

        // Fase 2 — RN-05: Gate InfoSec / SOC 2 / LGPD em UTC
        List<Quote> compliantQuotes =
                activeQuotes.stream()
                        .filter(
                                q ->
                                        policyService.isInfosecCompliant(
                                                q.getSupplier(),
                                                catalogItem.getCategory(),
                                                catalogItem.getDataClassification(),
                                                todayUtc))
                        .toList();

        if (compliantQuotes.isEmpty()
                || (requestedSupplier != null
                        && !policyService.isInfosecCompliant(
                                requestedSupplier,
                                catalogItem.getCategory(),
                                catalogItem.getDataClassification(),
                                todayUtc))) {
            return persistAndAuditRejected(
                    idempotencyKey,
                    requestHash,
                    requester,
                    department,
                    catalogItem.getId(),
                    itemName,
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    RuleCode.INFOSEC_COMPLIANCE_FAILED.code(),
                    "Fornecedor nao atende aos requisitos de InfoSec/SOC 2/LGPD para classificacao "
                            + catalogItem.getDataClassification(),
                    request,
                    now,
                    expectedPreview);
        }

        // Fase 2 — RN-07: SLA e melhor cotacao elegivel
        PolicyService.QuoteSelectionResult selection =
                policyService.selectOptimalQuote(
                        compliantQuotes, request.maxDeliveryDays(), request.supplierId());
        if (selection.rejection() != null) {
            return persistAndAuditRejected(
                    idempotencyKey,
                    requestHash,
                    requester,
                    department,
                    catalogItem.getId(),
                    itemName,
                    request.quantity(),
                    request.maxDeliveryDays(),
                    request.supplierId(),
                    selection.rejection().ruleTriggered(),
                    selection.rejection().reason(),
                    request,
                    now,
                    expectedPreview);
        }

        Quote selectedQuote = selection.selectedQuote();
        Supplier selectedSupplier = selectedQuote.getSupplier();

        // Fase 2 — RN-08 e RN-09: TCV e classificacao CAPEX/OPEX
        BigDecimal unitPrice = selectedQuote.getUnitPrice();
        BigDecimal totalAmount =
                policyService.calculateTcv(
                        unitPrice, catalogItem.getBillingCycle(), request.quantity());
        ExpenseType expenseType =
                policyService.classifyExpenseType(catalogItem.getCategory(), unitPrice);

        if (expectedPreview != null) {
            if (unitPrice.compareTo(expectedPreview.unitPrice()) != 0
                    || totalAmount.compareTo(expectedPreview.totalAmount()) != 0) {
                throw new ConflictException(
                        "Preco ou valor total divergente do preview (preview: R$ "
                                + expectedPreview.totalAmount()
                                + ", atual: R$ "
                                + totalAmount
                                + "). Solicite um novo preview antes de confirmar.",
                        RuleCode.PREVIEW_PRICE_CHANGED.code());
            }
            if (expectedPreview.supplierId() == null) {
                throw new ConflictException(
                        "Fornecedor do preview obrigatorio para confirmar o pedido. Solicite um novo preview antes de confirmar.",
                        RuleCode.PREVIEW_SUPPLIER_CHANGED.code());
            }
            if (!expectedPreview.supplierId().equals(selectedSupplier.getId())) {
                throw new ConflictException(
                        "O fornecedor elegivel mudou desde o preview. Solicite um novo preview antes de confirmar.",
                        RuleCode.PREVIEW_SUPPLIER_CHANGED.code());
            }
            if (expectedPreview.expenseType() != null
                    && expectedPreview.expenseType() != expenseType) {
                throw new ConflictException(
                        "A classificacao contabil (CAPEX/OPEX) mudou desde o preview. Solicite um novo preview antes de confirmar.",
                        RuleCode.PREVIEW_EXPENSE_TYPE_CHANGED.code());
            }
            if (expectedPreview.deliveryDays() != null
                    && !expectedPreview.deliveryDays().equals(selectedQuote.getDeliveryDays())) {
                throw new ConflictException(
                        "O prazo de entrega mudou desde o preview. Solicite um novo preview antes de confirmar.",
                        RuleCode.PREVIEW_DELIVERY_CHANGED.code());
            }
        }

        // Ordem global aciclica de locks: advisory lock por requester -> Budget(TI, expenseType)
        // FOR UPDATE
        orderRepository.acquireRequesterAdvisoryLock(requester);
        Budget budget =
                budgetRepository
                        .findByDepartmentAndExpenseTypeForUpdate(
                                PolicyService.ALLOWED_DEPARTMENT, expenseType)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Orcamento do departamento TI/"
                                                        + expenseType
                                                        + " nao encontrado"));

        BigDecimal recentSpend24h =
                orderRepository.sumRecentSpend24h(requester, now.minusHours(24));

        PolicyService.PolicyDecision decision =
                policyService.evaluateWithDoA(
                        department,
                        selectedSupplier,
                        budget,
                        totalAmount,
                        recentSpend24h,
                        request.quantity(),
                        activeQuotes.size());

        if (expectedPreview != null && decision.status() == OrderStatus.REJECTED) {
            throw new UnprocessableEntityException(
                    decision.ruleTriggered(),
                    decision.reason() != null
                            ? decision.reason()
                            : "Pedido nao pode ser confirmado pelas regras vigentes.");
        }
        if (expectedPreview != null) {
            if (expectedPreview.predictedStatus() != null
                    && expectedPreview.predictedStatus() != decision.status()) {
                throw new ConflictException(
                        "O status previsto do pedido mudou desde o preview. Solicite um novo preview antes de confirmar.",
                        RuleCode.PREVIEW_STATUS_CHANGED.code());
            }
            if (expectedPreview.expectedApproverRole() != null
                    && expectedPreview.expectedApproverRole() != decision.requiredApproverRole()) {
                throw new ConflictException(
                        "A alcada de aprovacao exigida mudou desde o preview. Solicite um novo preview antes de confirmar.",
                        RuleCode.PREVIEW_APPROVER_CHANGED.code());
            }
        }

        PurchaseOrder order =
                new PurchaseOrder(
                        idempotencyKey,
                        requester,
                        department,
                        catalogItem.getId(),
                        catalogItem.getItemName(),
                        request.quantity(),
                        request.maxDeliveryDays(),
                        selectedSupplier.getId(),
                        unitPrice,
                        totalAmount,
                        expenseType,
                        decision.status(),
                        decision.ruleTriggered(),
                        decision.reason(),
                        now);
        order.setRequiredApproverRole(decision.requiredApproverRole());
        order.setBeneficiaryTeam(request.beneficiaryTeam());

        if (decision.status() == OrderStatus.APPROVED) {
            budget.debitAuto(totalAmount);
            budgetRepository.save(budget);
            order.markBudgetState(BudgetState.DEBITED, now);
        } else if (decision.status() == OrderStatus.PENDING_APPROVAL) {
            budget.reserve(totalAmount);
            budgetRepository.save(budget);
            order.markBudgetState(BudgetState.RESERVED, now);
            order.setHoldExpiresAt(now.plus(holdTtl));
        }

        PurchaseOrder saved = orderRepository.save(order);
        try {
            idempotencyService.save(idempotencyKey, requestHash, saved.getId(), 201);
        } catch (DataIntegrityViolationException e) {
            Optional<IdempotencyKeyRecord> winner =
                    idempotencyService.findAndValidate(idempotencyKey, requestHash);
            if (winner.isPresent() && winner.get().getPurchaseOrderId() != null) {
                PurchaseOrder existingPo =
                        orderRepository
                                .findById(winner.get().getPurchaseOrderId())
                                .orElseThrow(
                                        () ->
                                                new ResourceNotFoundException(
                                                        "Pedido associado a chave nao encontrado"));
                return new CreateOrderResult(existingPo, false);
            }
            throw e;
        }

        auditService.record(
                saved.getId(),
                saved.getRequester(),
                saved.getSupplierId(),
                saved.getStatus().name(),
                decision.ruleTriggered(),
                request.agentJustification(),
                request.promptTokens() != null ? request.promptTokens() : 0,
                request.completionTokens() != null ? request.completionTokens() : 0,
                request.estimatedCostUsd() != null ? request.estimatedCostUsd() : BigDecimal.ZERO);

        metrics.recordOrderCreated(saved.getStatus(), saved.getExpenseType());
        if (saved.getStatus() == OrderStatus.REJECTED) {
            metrics.recordOrderRejected(decision.ruleTriggered());
        }
        return new CreateOrderResult(saved, true);
    }

    private String checkInternalInventory(CatalogItem catalogItem, int quantity) {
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
            return null;
        }
        int totalAvailable = lots.stream().mapToInt(InternalInventory::getAvailableQuantity).sum();
        if (totalAvailable >= quantity) {
            String refs =
                    lots.stream()
                            .map(InternalInventory::getSourceReference)
                            .collect(Collectors.joining(", "));
            return "Saldo interno disponivel ("
                    + totalAvailable
                    + " unid.) para alocacao via Service Desk/ITAM. Fontes: "
                    + refs;
        }
        return null;
    }

    private CreateOrderResult persistAndAuditRejected(
            String idempotencyKey,
            String requestHash,
            String requester,
            String department,
            Long catalogItemId,
            String itemName,
            Integer quantity,
            Integer maxDeliveryDays,
            Long supplierId,
            String ruleTriggered,
            String reason,
            CreateOrderRequest request,
            OffsetDateTime now,
            ExpectedPreview expectedPreview) {
        if (expectedPreview != null) {
            throw new UnprocessableEntityException(
                    ruleTriggered,
                    reason != null
                            ? reason
                            : "Pedido nao pode ser confirmado pelas regras vigentes.");
        }
        PurchaseOrder order =
                new PurchaseOrder(
                        idempotencyKey,
                        requester,
                        department,
                        catalogItemId,
                        itemName,
                        quantity,
                        maxDeliveryDays,
                        supplierId,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        null,
                        OrderStatus.REJECTED,
                        ruleTriggered,
                        reason,
                        now);
        order.setBeneficiaryTeam(request.beneficiaryTeam());

        PurchaseOrder saved = orderRepository.save(order);
        try {
            idempotencyService.save(idempotencyKey, requestHash, saved.getId(), 201);
        } catch (DataIntegrityViolationException e) {
            Optional<IdempotencyKeyRecord> winner =
                    idempotencyService.findAndValidate(idempotencyKey, requestHash);
            if (winner.isPresent() && winner.get().getPurchaseOrderId() != null) {
                PurchaseOrder existingPo =
                        orderRepository
                                .findById(winner.get().getPurchaseOrderId())
                                .orElseThrow(
                                        () ->
                                                new ResourceNotFoundException(
                                                        "Pedido associado a chave nao encontrado"));
                return new CreateOrderResult(existingPo, false);
            }
            throw e;
        }

        auditService.record(
                saved.getId(),
                saved.getRequester(),
                saved.getSupplierId(),
                saved.getStatus().name(),
                ruleTriggered,
                request.agentJustification() != null ? request.agentJustification() : reason,
                request.promptTokens() != null ? request.promptTokens() : 0,
                request.completionTokens() != null ? request.completionTokens() : 0,
                request.estimatedCostUsd() != null ? request.estimatedCostUsd() : BigDecimal.ZERO);

        metrics.recordOrderCreated(saved.getStatus(), saved.getExpenseType());
        metrics.recordOrderRejected(ruleTriggered);
        return new CreateOrderResult(saved, true);
    }

    @Transactional(noRollbackFor = UnprocessableEntityException.class)
    @BusinessRule(
            id = "RN-13",
            title = "Aprovacao humana HITL e Segregacao de Funcoes (SoD)",
            phase = "HITL",
            summary =
                    "Solicitante nunca pode decidir o proprio pedido (422 SOD_VIOLATION, auditado sem rollback); aprovar move reserved->spent, rejeitar move reserved->available.",
            codes = {RuleCode.SOD_VIOLATION, RuleCode.HUMAN_APPROVED, RuleCode.HUMAN_REJECTED})
    @BusinessRule(
            id = "RN-14",
            title = "Hierarquia de cargo na aprovacao",
            phase = "HITL",
            summary =
                    "IT_DIRECTOR > IT_MANAGER; IT_MANAGER tentando decidir pedido IT_DIRECTOR recebe 422.",
            codes = {RuleCode.INSUFFICIENT_APPROVER_ROLE})
    public PurchaseOrder decideApproval(Long orderId, ApprovalDecisionRequest request) {
        // Lock ordenado aciclico: FOR NO KEY UPDATE em purchase_orders ANTES de FOR UPDATE em
        // budgets
        PurchaseOrder order =
                orderRepository
                        .findByIdForNoKeyUpdate(orderId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Pedido nao encontrado: " + orderId));

        if (order.getStatus() == OrderStatus.REJECTED
                && RULE_BUDGET_HOLD_EXPIRED.equals(order.getRuleTriggered())) {
            throw new ConflictException("Pedido expirado por TTL de reserva de orcamento");
        }
        if (request.approved() && order.getStatus() == OrderStatus.APPROVED) {
            return order;
        }
        if (!request.approved() && order.getStatus() == OrderStatus.REJECTED) {
            return order;
        }
        if (order.getStatus() != OrderStatus.PENDING_APPROVAL) {
            throw new ConflictException(
                    "Pedido nao esta aguardando aprovacao humana: " + order.getStatus());
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        if (order.getHoldExpiresAt() != null && !order.getHoldExpiresAt().isAfter(now)) {
            throw new ConflictException(
                    "Reserva de orcamento expirada; pedido aguardando liberacao automatica");
        }

        String approver = request.approver().trim();

        // RN-13: Segregacao de Funcoes (SoD) — sem REQUIRES_NEW, usa noRollbackFor
        if (approver.equalsIgnoreCase(order.getRequester().trim())) {
            auditService.record(
                    order.getId(),
                    approver,
                    order.getSupplierId(),
                    "APPROVAL_DENIED",
                    RuleCode.SOD_VIOLATION.code(),
                    "Solicitante nao pode aprovar ou rejeitar o proprio pedido",
                    0,
                    0,
                    BigDecimal.ZERO);
            throw new UnprocessableEntityException(
                    RuleCode.SOD_VIOLATION.code(),
                    "Solicitante nao pode aprovar ou rejeitar o proprio pedido");
        }

        // RN-14: Hierarquia de cargo (IT_DIRECTOR > IT_MANAGER)
        if (order.getRequiredApproverRole() == ApproverRole.IT_DIRECTOR
                && request.approverRole() != ApproverRole.IT_DIRECTOR) {
            auditService.record(
                    order.getId(),
                    approver,
                    order.getSupplierId(),
                    "APPROVAL_DENIED",
                    RuleCode.INSUFFICIENT_APPROVER_ROLE.code(),
                    "Pedido exige aprovacao de IT_DIRECTOR",
                    0,
                    0,
                    BigDecimal.ZERO);
            throw new UnprocessableEntityException(
                    RuleCode.INSUFFICIENT_APPROVER_ROLE.code(),
                    "Cargo " + request.approverRole() + " insuficiente; pedido exige IT_DIRECTOR");
        }

        String orderDepartment =
                order.getDepartment() != null && !order.getDepartment().isBlank()
                        ? order.getDepartment().trim()
                        : PolicyService.ALLOWED_DEPARTMENT;
        Budget budget =
                budgetRepository
                        .findByDepartmentAndExpenseTypeForUpdate(
                                orderDepartment, order.getExpenseType())
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Orcamento do departamento "
                                                        + orderDepartment
                                                        + "/"
                                                        + order.getExpenseType()
                                                        + " nao encontrado"));

        order.recordDecisionBy(approver, request.approverRole(), now);

        if (request.approved()) {
            if (order.getBudgetState() == BudgetState.RESERVED) {
                budget.commitReservation(order.getTotalAmount());
                budgetRepository.save(budget);
                order.markBudgetState(BudgetState.DEBITED, now);
            }
            order.markApproved(now);
            PurchaseOrder saved = orderRepository.save(order);
            auditService.record(
                    saved.getId(),
                    approver,
                    saved.getSupplierId(),
                    saved.getStatus().name(),
                    RuleCode.HUMAN_APPROVED.code(),
                    request.reason(),
                    0,
                    0,
                    BigDecimal.ZERO);
            metrics.recordApprovalDecision("APPROVED", request.approverRole());
            return saved;
        }

        if (order.getBudgetState() == BudgetState.RESERVED) {
            budget.releaseReservation(order.getTotalAmount());
            budgetRepository.save(budget);
            order.markBudgetState(BudgetState.RELEASED, now);
        }
        String reason =
                (request.reason() != null && !request.reason().isBlank())
                        ? request.reason()
                        : "Rejeitado na aprovacao humana";
        order.markRejected(reason, now);
        PurchaseOrder saved = orderRepository.save(order);
        auditService.record(
                saved.getId(),
                approver,
                saved.getSupplierId(),
                saved.getStatus().name(),
                RuleCode.HUMAN_REJECTED.code(),
                reason,
                0,
                0,
                BigDecimal.ZERO);
        metrics.recordApprovalDecision("REJECTED", request.approverRole());
        return saved;
    }

    @Transactional(readOnly = true)
    public PurchaseOrder findById(Long id) {
        return orderRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Pedido nao encontrado: " + id));
    }

    @Transactional(readOnly = true)
    public PurchaseOrder findByIdForRequester(Long id, String requester) {
        return orderRepository
                .findByIdAndRequesterNormalized(id, requester)
                .orElseThrow(() -> new ResourceNotFoundException("Pedido nao encontrado: " + id));
    }

    private static Optional<Supplier> findSupplierInActiveQuotes(
            List<Quote> activeQuotes, Long supplierId) {
        if (activeQuotes == null || supplierId == null) {
            return Optional.empty();
        }
        return activeQuotes.stream()
                .map(Quote::getSupplier)
                .filter(supplier -> supplier != null && supplierId.equals(supplier.getId()))
                .findFirst();
    }

    @Transactional(readOnly = true)
    public List<PurchaseOrder> findAll() {
        return orderRepository.findAll(Sort.by(Sort.Direction.DESC, "createdAt", "id"));
    }

    @Transactional(readOnly = true)
    public List<PurchaseOrder> findAll(OrderStatus status, int limit, int page) {
        var pageable = PaginationSupport.toPageable(limit, page);
        if (status != null) {
            return orderRepository.findByStatusOrderByCreatedAtDescIdDesc(status, pageable);
        }
        return orderRepository.findAllByOrderByCreatedAtDescIdDesc(pageable);
    }

    @Transactional(readOnly = true)
    public List<PurchaseOrder> findAllByRequester(String requester) {
        return orderRepository.findByRequesterNormalizedOrderByCreatedAtDescIdDesc(requester);
    }

    @Transactional(readOnly = true)
    public List<PurchaseOrder> findAllByRequester(
            String requester, OrderStatus status, int limit, int page) {
        var pageable = PaginationSupport.toPageable(limit, page);
        if (status != null) {
            return orderRepository.findByRequesterNormalizedAndStatusOrderByCreatedAtDescIdDesc(
                    requester, status, pageable);
        }
        return orderRepository.findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
                requester, pageable);
    }
}
