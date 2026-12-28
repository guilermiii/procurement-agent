package com.portfolio.procurement.agent.tools;

import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.service.OrderService;
import com.portfolio.procurement.service.PolicyService;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class ProcurementTools {

    public static final String CTX_IDEMPOTENCY_KEY = "idempotencyKey";
    public static final String CTX_REQUESTER = "requester";
    public static final String CTX_DEPARTMENT = "department";
    public static final String CTX_REQUEST_HASH = "requestHash";
    public static final String CTX_SUBMITTED_GUARD = "submittedGuard";

    private final QuoteRepository quoteRepository;
    private final BudgetRepository budgetRepository;
    private final CatalogItemRepository catalogItemRepository;
    private final InternalInventoryRepository inventoryRepository;
    private final OrderService orderService;
    private final PolicyService policyService;
    private final Clock clock;

    public ProcurementTools(
            QuoteRepository quoteRepository,
            BudgetRepository budgetRepository,
            CatalogItemRepository catalogItemRepository,
            InternalInventoryRepository inventoryRepository,
            OrderService orderService,
            PolicyService policyService,
            Clock clock) {
        this.quoteRepository = quoteRepository;
        this.budgetRepository = budgetRepository;
        this.catalogItemRepository = catalogItemRepository;
        this.inventoryRepository = inventoryRepository;
        this.orderService = orderService;
        this.policyService = policyService;
        this.clock = clock;
    }

    public record CatalogInventorySummary(
            boolean found,
            String itemName,
            ItemCategory category,
            String capabilityKey,
            BillingCycle billingCycle,
            DataClassification dataClassification,
            boolean sanctioned,
            List<String> sanctionedAlternatives,
            int totalAvailableInternalQuantity,
            List<String> sourceReferences) {}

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

    @Transactional(readOnly = true)
    @Tool(
            description =
                    "Consulta metadados do catalogo de TI (homologacao/Shadow IT, alternativas) e saldo de estoque interno ou pool de licencas SaaS.")
    public CatalogInventorySummary checkInternalInventoryAndCatalog(
            @ToolParam(description = "Nome do item a consultar") String itemName) {
        Optional<CatalogItem> itemOpt = catalogItemRepository.findByNormalizedItemName(itemName);
        if (itemOpt.isEmpty()) {
            return new CatalogInventorySummary(
                    false, itemName, null, null, null, null, false, List.of(), 0, List.of());
        }
        CatalogItem item = itemOpt.get();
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
        } else if (item.getCategory() == ItemCategory.SAAS) {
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
                totalQty,
                refs);
    }

    @Transactional(readOnly = true)
    @Tool(
            description =
                    "Lista todas as cotacoes de fornecedores ACTIVE para um item, ordenadas por elegibilidade InfoSec, menor preco e prazo.")
    public List<QuoteSummary> listQuotesForItem(
            @ToolParam(description = "Nome do item a cotar") String itemName) {
        LocalDate todayUtc = LocalDate.now(clock);
        List<Quote> quotes =
                quoteRepository.findActiveQuotesByItemName(itemName, SupplierStatus.ACTIVE);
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

    @Tool(description = "Consulta os saldos CAPEX e OPEX do orcamento de um departamento.")
    public List<BudgetSummary> getDepartmentBudgets(
            @ToolParam(description = "Nome do departamento (atende apenas TI)") String department) {
        List<Budget> budgets =
                budgetRepository.findByDepartmentIgnoreCaseOrderByExpenseTypeAsc(department.trim());
        return budgets.stream()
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
    }

    @Tool(
            description =
                    "Submete um pedido de compra passando pelas regras deterministicas, idempotencia e auditoria. Pode ser chamada no maximo 1 vez por requisicao.")
    public OrderResponse submitPurchaseOrder(
            @ToolParam(description = "Departamento solicitante") String department,
            @ToolParam(description = "Nome do item") String itemName,
            @ToolParam(description = "Quantidade desejada") Integer quantity,
            @ToolParam(description = "ID do fornecedor escolhido (opcional)") Long supplierId,
            @ToolParam(description = "Prazo maximo de entrega em dias (opcional)")
                    Integer maxDeliveryDays,
            @ToolParam(description = "Justificativa curta do agente") String justification,
            ToolContext toolContext) {
        Map<String, Object> ctx = toolContext != null ? toolContext.getContext() : Map.of();
        String idempotencyKey = (String) ctx.get(CTX_IDEMPOTENCY_KEY);
        String requester = (String) ctx.get(CTX_REQUESTER);
        String ctxDepartment = (String) ctx.get(CTX_DEPARTMENT);
        String requestHash = (String) ctx.get(CTX_REQUEST_HASH);
        AtomicBoolean guard = (AtomicBoolean) ctx.get(CTX_SUBMITTED_GUARD);

        if (idempotencyKey == null || requester == null) {
            throw new IllegalStateException(
                    "ToolContext ausente: idempotencyKey e requester sao obrigatorios");
        }
        if (guard != null && !guard.compareAndSet(false, true)) {
            throw new IllegalStateException("submitPurchaseOrder ja foi chamada nesta requisicao");
        }

        String effectiveDepartment =
                (ctxDepartment != null && !ctxDepartment.isBlank()) ? ctxDepartment : department;

        CreateOrderRequest request =
                new CreateOrderRequest(
                        requester,
                        effectiveDepartment,
                        itemName,
                        quantity,
                        supplierId,
                        maxDeliveryDays,
                        justification,
                        0,
                        0,
                        BigDecimal.ZERO);
        OrderService.CreateOrderResult result =
                orderService.createOrder(idempotencyKey, request, requestHash);
        return OrderResponse.from(result.order());
    }
}
