package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.BudgetState;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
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
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Sort;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock private PurchaseOrderRepository orderRepository;
    @Mock private SupplierRepository supplierRepository;
    @Mock private BudgetRepository budgetRepository;
    @Mock private QuoteRepository quoteRepository;
    @Mock private CatalogItemRepository catalogItemRepository;
    @Mock private InternalInventoryRepository inventoryRepository;
    @Mock private IdempotencyService idempotencyService;
    @Mock private AuditService auditService;

    private PolicyService policyService;
    private OrderService orderService;
    private Clock fixedClock;

    @BeforeEach
    void setUp() {
        policyService = new PolicyService();
        fixedClock = Clock.fixed(Instant.parse("2026-12-27T12:00:00Z"), ZoneOffset.UTC);
        orderService =
                new OrderService(
                        orderRepository,
                        supplierRepository,
                        budgetRepository,
                        quoteRepository,
                        catalogItemRepository,
                        inventoryRepository,
                        policyService,
                        idempotencyService,
                        auditService,
                        fixedClock);
    }

    private void setId(Object entity, Long id) {
        try {
            Field f = entity.getClass().getDeclaredField("id");
            f.setAccessible(true);
            f.set(entity, id);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void shouldReturnExistingOrderWhenIdempotencyKeyMatches() {
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "gui", "TI", "Mouse", 2, 1L, null, "ok", 10, 5, BigDecimal.ZERO);
        PurchaseOrder existing =
                new PurchaseOrder(
                        "key-1",
                        "gui",
                        "TI",
                        "Mouse",
                        2,
                        1L,
                        new BigDecimal("300.00"),
                        OrderStatus.APPROVED,
                        null);

        when(idempotencyService.computeHash(req)).thenReturn("hash-1");
        when(idempotencyService.findAndValidate("key-1", "hash-1"))
                .thenReturn(Optional.of(new IdempotencyKeyRecord("key-1", "hash-1", 10L, 201)));
        when(orderRepository.findById(10L)).thenReturn(Optional.of(existing));

        OrderService.CreateOrderResult result = orderService.createOrder("key-1", req);

        assertThat(result.created()).isFalse();
        assertThat(result.order()).isSameAs(existing);
        verify(orderRepository, never()).save(any());
        verify(budgetRepository, never()).save(any());
    }

    @Test
    void shouldRejectNonTiDepartmentInPhase1WithoutCatalogLookup() {
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "ana",
                        "Financeiro",
                        "caderno",
                        1,
                        null,
                        null,
                        "uso interno",
                        0,
                        0,
                        BigDecimal.ZERO);

        when(idempotencyService.computeHash(req)).thenReturn("hash-fin");
        when(idempotencyService.findAndValidate("key-fin", "hash-fin"))
                .thenReturn(Optional.empty());
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result = orderService.createOrder("key-fin", req);

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.order().getRuleTriggered()).isEqualTo("DEPARTMENT_NOT_ALLOWED");
        verify(catalogItemRepository, never()).findByNormalizedItemName(any());
    }

    @Test
    void shouldRejectShadowItWithSanctionedAlternatives() {
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "carlos",
                        "TI",
                        "trello gratuito",
                        1,
                        null,
                        null,
                        "gestao",
                        0,
                        0,
                        BigDecimal.ZERO);
        CatalogItem unsanctioned =
                new CatalogItem(
                        "trello gratuito",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        false);
        CatalogItem alt =
                new CatalogItem(
                        "jira software",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true);

        when(idempotencyService.computeHash(req)).thenReturn("hash-shadow");
        when(idempotencyService.findAndValidate("key-shadow", "hash-shadow"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("trello gratuito"))
                .thenReturn(Optional.of(unsanctioned));
        when(catalogItemRepository.findByCapabilityKeyAndSanctionedTrueOrderByItemNameAsc(
                        "project_management"))
                .thenReturn(List.of(alt));
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result = orderService.createOrder("key-shadow", req);

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.order().getRuleTriggered()).isEqualTo("SHADOW_IT_UNSANCTIONED_TOOL");
        assertThat(result.order().getRejectionReason()).contains("jira software");
    }

    @Test
    void shouldBlockPurchaseWhenSumOfInternalInventoryLotsSatisfiesQuantity() {
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "carlos", "TI", "cabo HDMI", 3, null, null, "cabos", 0, 0, BigDecimal.ZERO);
        CatalogItem item =
                new CatalogItem(
                        "cabo HDMI",
                        ItemCategory.PERIPHERAL,
                        "peripheral_cable",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(item, 5L);

        when(idempotencyService.computeHash(req)).thenReturn("hash-inv");
        when(idempotencyService.findAndValidate("key-inv", "hash-inv"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("cabo HDMI"))
                .thenReturn(Optional.of(item));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        5L, InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(
                        List.of(
                                new InternalInventory(
                                        5L,
                                        "peripheral_cable",
                                        InventoryType.HARDWARE_STOCK,
                                        2,
                                        "DEP-SP"),
                                new InternalInventory(
                                        5L,
                                        "peripheral_cable",
                                        InventoryType.HARDWARE_STOCK,
                                        2,
                                        "DEP-RJ")));
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result = orderService.createOrder("key-inv", req);

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.order().getRuleTriggered())
                .isEqualTo("INTERNAL_STOCK_OR_LICENSE_AVAILABLE");
        assertThat(result.order().getRejectionReason()).contains("DEP-SP").contains("DEP-RJ");
    }

    @Test
    void shouldCommitReservationOnHumanApprovalAndEnforceSodAndRoleHierarchy() {
        PurchaseOrder order =
                new PurchaseOrder(
                        "key-2",
                        "gui",
                        "TI",
                        1L,
                        "monitor 27 polegadas",
                        1,
                        null,
                        1L,
                        new BigDecimal("6200.00"),
                        new BigDecimal("6200.00"),
                        ExpenseType.CAPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "DIRECTOR_APPROVAL_UP_TO_25000",
                        null,
                        OffsetDateTime.now(fixedClock));
        order.setRequiredApproverRole(ApproverRole.IT_DIRECTOR);
        order.markBudgetState(BudgetState.RESERVED);

        Budget budget = new Budget("TI", ExpenseType.CAPEX, new BigDecimal("50000.00"));
        budget.reserve(new BigDecimal("6200.00"));

        when(orderRepository.findByIdForNoKeyUpdate(1L)).thenReturn(Optional.of(order));

        // SoD violation -> 422 + audit log
        assertThatThrownBy(
                        () ->
                                orderService.decideApproval(
                                        1L,
                                        new ApprovalDecisionRequest(
                                                "gui", ApproverRole.IT_DIRECTOR, true, "auto")))
                .isInstanceOf(UnprocessableEntityException.class)
                .hasMessageContaining("proprio pedido");

        // Insufficient role -> 422 + audit log
        assertThatThrownBy(
                        () ->
                                orderService.decideApproval(
                                        1L,
                                        new ApprovalDecisionRequest(
                                                "gestor",
                                                ApproverRole.IT_MANAGER,
                                                true,
                                                "aprovado")))
                .isInstanceOf(UnprocessableEntityException.class)
                .hasMessageContaining("IT_DIRECTOR");

        // Valid IT_DIRECTOR approval commits reservation
        when(budgetRepository.findByDepartmentAndExpenseTypeForUpdate("TI", ExpenseType.CAPEX))
                .thenReturn(Optional.of(budget));
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        PurchaseOrder approved =
                orderService.decideApproval(
                        1L,
                        new ApprovalDecisionRequest(
                                "helena.diretora", ApproverRole.IT_DIRECTOR, true, "ok"));

        assertThat(approved.getStatus()).isEqualTo(OrderStatus.APPROVED);
        assertThat(approved.getBudgetState()).isEqualTo(BudgetState.DEBITED);
        assertThat(budget.getReservedBudget()).isEqualByComparingTo("0.00");
        assertThat(budget.getSpentBudget()).isEqualByComparingTo("6200.00");
        assertThat(budget.getAvailableBudget()).isEqualByComparingTo("43800.00");
    }

    @Test
    void shouldAutoApproveAndDebitOpexBudgetForOptimalQuoteUpTo500() {
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "gui",
                        "TI",
                        "mouse sem fio",
                        1,
                        null,
                        null,
                        "menor preco",
                        100,
                        40,
                        new BigDecimal("0.0002"));

        CatalogItem item =
                new CatalogItem(
                        "mouse sem fio",
                        ItemCategory.PERIPHERAL,
                        "peripheral_mouse",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(item, 10L);

        Supplier s1 = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        setId(s1, 1L);
        Supplier s2 = new Supplier("InforExpress", SupplierStatus.ACTIVE);
        setId(s2, 2L);
        Supplier s3 = new Supplier("MegaTI", SupplierStatus.ACTIVE);
        setId(s3, 3L);

        Quote q1 = new Quote(s1, item, "mouse sem fio", new BigDecimal("150.00"), 2);
        Quote q2 = new Quote(s2, item, "mouse sem fio", new BigDecimal("165.00"), 1);
        Quote q3 = new Quote(s3, item, "mouse sem fio", new BigDecimal("180.00"), 3);

        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"));

        when(idempotencyService.computeHash(req)).thenReturn("hash-3");
        when(idempotencyService.findAndValidate("key-3", "hash-3")).thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("mouse sem fio"))
                .thenReturn(Optional.of(item));
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(10L, SupplierStatus.ACTIVE))
                .thenReturn(List.of(q1, q2, q3));
        when(budgetRepository.findByDepartmentAndExpenseTypeForUpdate("TI", ExpenseType.OPEX))
                .thenReturn(Optional.of(budget));
        when(orderRepository.sumRecentSpend24h(eq("gui"), any())).thenReturn(BigDecimal.ZERO);
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result = orderService.createOrder("key-3", req);

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.APPROVED);
        assertThat(result.order().getBudgetState()).isEqualTo(BudgetState.DEBITED);
        assertThat(budget.getSpentBudget()).isEqualByComparingTo("150.00");
        assertThat(budget.getAvailableBudget()).isEqualByComparingTo("19850.00");
        verify(orderRepository).acquireRequesterAdvisoryLock("gui");
    }

    @Test
    void shouldThrowIllegalArgumentBeforeComputeHashWhenRequesterOrDepartmentMissing() {
        CreateOrderRequest missingRequester =
                new CreateOrderRequest(null, "TI", "mouse", 1, null, null, "ok", 0, 0, null);
        CreateOrderRequest blankDept =
                new CreateOrderRequest("gui", "   ", "mouse", 1, null, null, "ok", 0, 0, null);

        assertThatThrownBy(() -> orderService.createOrder("key-null-req", missingRequester))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Solicitante");
        assertThatThrownBy(() -> orderService.createOrder("key-blank-dept", blankDept))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Departamento");
        verify(idempotencyService, never()).computeHash(any());
    }

    @Test
    void shouldRecordRejectedMetricAndUseDeterministicOrderSortAndClockOnMutations() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        ProcurementMetrics metrics = new ProcurementMetrics(registry);
        OrderService instrumented =
                new OrderService(
                        orderRepository,
                        supplierRepository,
                        budgetRepository,
                        quoteRepository,
                        catalogItemRepository,
                        inventoryRepository,
                        policyService,
                        idempotencyService,
                        auditService,
                        fixedClock,
                        Duration.ofHours(24),
                        metrics);

        CreateOrderRequest nonTi =
                new CreateOrderRequest("ana", "RH", "mouse", 1, null, null, "ok", 0, 0, null);
        when(idempotencyService.computeHash(nonTi)).thenReturn("hash-rh");
        when(idempotencyService.findAndValidate("key-rh", "hash-rh")).thenReturn(Optional.empty());
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        instrumented.createOrder("key-rh", nonTi);

        assertThat(
                        registry.find(ProcurementMetrics.ORDERS_REJECTED)
                                .tag("rule", "DEPARTMENT_NOT_ALLOWED")
                                .counter()
                                .count())
                .isEqualTo(1.0);

        instrumented.findAll();
        verify(orderRepository).findAll(Sort.by(Sort.Direction.DESC, "createdAt", "id"));

        OffsetDateTime fixedNow = OffsetDateTime.now(fixedClock);
        PurchaseOrder po =
                new PurchaseOrder(
                        "k-clock",
                        "alice",
                        "TI",
                        1L,
                        "Monitor",
                        1,
                        null,
                        1L,
                        new BigDecimal("1000.00"),
                        new BigDecimal("1000.00"),
                        ExpenseType.OPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "MANAGER_APPROVAL_UP_TO_5000",
                        null,
                        fixedNow.minusHours(1));
        po.markBudgetState(BudgetState.RESERVED, fixedNow);
        assertThat(po.getUpdatedAt()).isEqualTo(fixedNow);
        po.recordDecisionBy("bob", ApproverRole.IT_MANAGER, fixedNow);
        assertThat(po.getUpdatedAt()).isEqualTo(fixedNow);
        po.markApproved(fixedNow);
        assertThat(po.getUpdatedAt()).isEqualTo(fixedNow);
    }

    @Test
    void shouldAllowNullIdentityFieldsInAgentOrderRequestValidation() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            var validator = factory.getValidator();
            var valid =
                    new com.portfolio.procurement.dto.AgentOrderRequest(
                            null, "Preciso de 1 monitor");
            var invalid = new com.portfolio.procurement.dto.AgentOrderRequest(null, "   ");
            assertThat(validator.validate(valid)).isEmpty();
            assertThat(validator.validate(invalid)).hasSize(1);
        }
    }

    @Test
    void shouldThrowNotFoundForMissingCatalogItemOnDirectCreateOrder() {
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice",
                        "TI",
                        "windows-server",
                        2,
                        null,
                        null,
                        "servidor",
                        0,
                        0,
                        BigDecimal.ZERO);

        when(idempotencyService.computeHash(req)).thenReturn("hash-missing-direct");
        when(idempotencyService.findAndValidate("key-missing-direct", "hash-missing-direct"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("windows-server"))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.createOrder("key-missing-direct", req))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("windows-server");
        verify(orderRepository, never()).save(any());
    }

    @Test
    void shouldRejectMissingCatalogItemWithout404WhenCreatedForAgent() {
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice",
                        "TI",
                        "windows-server",
                        2,
                        null,
                        null,
                        "licenca servidor",
                        0,
                        0,
                        BigDecimal.ZERO);

        when(idempotencyService.findAndValidate("key-missing-agent", "hash-missing-agent"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("windows-server"))
                .thenReturn(Optional.empty());
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result =
                orderService.createOrderForAgent("key-missing-agent", req, "hash-missing-agent");

        assertThat(result.created()).isTrue();
        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.order().getRuleTriggered())
                .isEqualTo(OrderService.RULE_CATALOG_ITEM_NOT_FOUND);
        assertThat(result.order().getTotalAmount()).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(result.order().getBudgetState()).isEqualTo(BudgetState.NONE);
        assertThat(result.order().getRejectionReason()).contains("windows-server");
        verify(auditService)
                .record(
                        any(),
                        eq("alice"),
                        eq(null),
                        eq("REJECTED"),
                        eq(OrderService.RULE_CATALOG_ITEM_NOT_FOUND),
                        eq("licenca servidor"),
                        eq(0),
                        eq(0),
                        eq(BigDecimal.ZERO));
    }

    @Test
    void shouldTruncateOverlongMissingItemNameWhenCreatedForAgent() {
        String overlongItem = "x".repeat(250);
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice",
                        "TI",
                        overlongItem,
                        1,
                        null,
                        null,
                        "item longo",
                        0,
                        0,
                        BigDecimal.ZERO);

        when(idempotencyService.findAndValidate("key-long-agent", "hash-long-agent"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName(overlongItem))
                .thenReturn(Optional.empty());
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result =
                orderService.createOrderForAgent("key-long-agent", req, "hash-long-agent");

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.order().getRuleTriggered())
                .isEqualTo(OrderService.RULE_CATALOG_ITEM_NOT_FOUND);
        assertThat(result.order().getItemName()).hasSize(200);
        assertThat(result.order().getRejectionReason()).hasSize(39 + 200);
    }

    @Test
    void shouldReuseActiveQuotesWithoutSupplierOrSingleQuoteLookupWhenSupplierIsActiveAndQuoted() {
        CatalogItem notebook =
                new CatalogItem(
                        "notebook",
                        ItemCategory.HARDWARE,
                        "hardware_laptop",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(notebook, 1L);

        Supplier s1 = new Supplier("TechA", SupplierStatus.ACTIVE);
        Supplier s2 = new Supplier("TechB", SupplierStatus.ACTIVE);
        Supplier s3 = new Supplier("TechC", SupplierStatus.ACTIVE);
        setId(s1, 10L);
        setId(s2, 11L);
        setId(s3, 12L);

        Quote q1 = new Quote(s1, notebook, "notebook", new BigDecimal("400.00"), 3);
        Quote q2 = new Quote(s2, notebook, "notebook", new BigDecimal("450.00"), 3);
        Quote q3 = new Quote(s3, notebook, "notebook", new BigDecimal("480.00"), 3);

        Budget opex = new Budget("TI", ExpenseType.OPEX, new BigDecimal("10000.00"));
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice", "TI", "notebook", 1, 10L, null, "ok", 0, 0, BigDecimal.ZERO);

        when(idempotencyService.computeHash(req)).thenReturn("hash-active-sup");
        when(idempotencyService.findAndValidate("key-active-sup", "hash-active-sup"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("notebook"))
                .thenReturn(Optional.of(notebook));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        1L, InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of());
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(1L, SupplierStatus.ACTIVE))
                .thenReturn(List.of(q1, q2, q3));
        when(budgetRepository.findByDepartmentAndExpenseTypeForUpdate("TI", ExpenseType.OPEX))
                .thenReturn(Optional.of(opex));
        when(orderRepository.sumRecentSpend24h(eq("alice"), any())).thenReturn(BigDecimal.ZERO);
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result = orderService.createOrder("key-active-sup", req);

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.APPROVED);
        assertThat(result.order().getSupplierId()).isEqualTo(10L);
        verify(supplierRepository, never()).findById(any());
        verify(quoteRepository, never()).findBySupplierIdAndCatalogItemId(any(), any());
    }

    @Test
    void shouldPreserveSupplierBlockedPrecedenceWhenFewerThanThreeActiveQuotes() {
        CatalogItem notebook =
                new CatalogItem(
                        "notebook",
                        ItemCategory.HARDWARE,
                        "hardware_laptop",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(notebook, 1L);

        Supplier active = new Supplier("TechA", SupplierStatus.ACTIVE);
        Supplier blocked = new Supplier("BlockedCorp", SupplierStatus.BLOCKED);
        setId(active, 10L);
        setId(blocked, 99L);

        Quote q1 = new Quote(active, notebook, "notebook", new BigDecimal("400.00"), 3);
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice", "TI", "notebook", 1, 99L, null, "blocked", 0, 0, BigDecimal.ZERO);

        when(idempotencyService.computeHash(req)).thenReturn("hash-blocked-sup");
        when(idempotencyService.findAndValidate("key-blocked-sup", "hash-blocked-sup"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("notebook"))
                .thenReturn(Optional.of(notebook));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        1L, InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of());
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(1L, SupplierStatus.ACTIVE))
                .thenReturn(List.of(q1));
        when(supplierRepository.findById(99L)).thenReturn(Optional.of(blocked));
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result = orderService.createOrder("key-blocked-sup", req);

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.order().getRuleTriggered()).isEqualTo("SUPPLIER_BLOCKED");
        verify(quoteRepository, never()).findBySupplierIdAndCatalogItemId(any(), any());
    }

    @Test
    void shouldThrowNotFoundForMissingSupplierOnDirectCreateOrder() {
        CatalogItem notebook =
                new CatalogItem(
                        "notebook",
                        ItemCategory.HARDWARE,
                        "hardware_laptop",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(notebook, 1L);

        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice",
                        "TI",
                        "notebook",
                        1,
                        999999L,
                        null,
                        "missing sup",
                        0,
                        0,
                        BigDecimal.ZERO);

        when(idempotencyService.computeHash(req)).thenReturn("hash-missing-sup");
        when(idempotencyService.findAndValidate("key-missing-sup", "hash-missing-sup"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("notebook"))
                .thenReturn(Optional.of(notebook));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        1L, InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of());
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(1L, SupplierStatus.ACTIVE))
                .thenReturn(List.of());
        when(supplierRepository.findById(999999L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> orderService.createOrder("key-missing-sup", req))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("999999");
        verify(orderRepository, never()).save(any());
        verify(quoteRepository, never()).findBySupplierIdAndCatalogItemId(any(), any());
    }

    @Test
    void shouldRejectActiveSupplierWithoutQuoteAbsentFromActiveQuotesWithoutExtraQuoteQuery() {
        CatalogItem notebook =
                new CatalogItem(
                        "notebook",
                        ItemCategory.HARDWARE,
                        "hardware_laptop",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(notebook, 1L);

        Supplier activeNoQuote = new Supplier("NoQuoteCorp", SupplierStatus.ACTIVE);
        setId(activeNoQuote, 55L);
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice", "TI", "notebook", 1, 55L, null, "no quote", 0, 0, BigDecimal.ZERO);

        when(idempotencyService.computeHash(req)).thenReturn("hash-no-quote");
        when(idempotencyService.findAndValidate("key-no-quote", "hash-no-quote"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("notebook"))
                .thenReturn(Optional.of(notebook));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        1L, InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of());
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(1L, SupplierStatus.ACTIVE))
                .thenReturn(List.of());
        when(supplierRepository.findById(55L)).thenReturn(Optional.of(activeNoQuote));
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result = orderService.createOrder("key-no-quote", req);

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(result.order().getRuleTriggered()).isEqualTo("QUOTE_NOT_FOUND_FOR_SUPPLIER");
        verify(quoteRepository, never()).findBySupplierIdAndCatalogItemId(any(), any());
    }

    @Test
    void shouldFailClosedWhenRequiredApproverRoleOrActualRoleIsNull() {
        PurchaseOrder nullRequired =
                new PurchaseOrder(
                        "k-null-req",
                        "alice",
                        "TI",
                        1L,
                        "Monitor",
                        1,
                        null,
                        1L,
                        new BigDecimal("1000.00"),
                        new BigDecimal("1000.00"),
                        ExpenseType.OPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "COORDINATOR_APPROVAL_UP_TO_2000",
                        null,
                        OffsetDateTime.now().minusHours(1));
        setId(nullRequired, 90L);
        nullRequired.markBudgetState(BudgetState.RESERVED, OffsetDateTime.now());
        when(orderRepository.findByIdForNoKeyUpdate(90L)).thenReturn(Optional.of(nullRequired));

        assertThatThrownBy(
                        () ->
                                orderService.decideApproval(
                                        90L,
                                        new ApprovalDecisionRequest(
                                                "coord.ti",
                                                ApproverRole.IT_COORDINATOR,
                                                true,
                                                "ok")))
                .isInstanceOf(UnprocessableEntityException.class)
                .hasMessageContaining("INDEFINIDO");

        verify(auditService)
                .record(
                        eq(90L),
                        eq("coord.ti"),
                        any(),
                        eq("APPROVAL_DENIED"),
                        eq("INSUFFICIENT_APPROVER_ROLE"),
                        any(),
                        eq(0),
                        eq(0),
                        eq(BigDecimal.ZERO));

        PurchaseOrder nullActualOrder =
                new PurchaseOrder(
                        "k-null-actual",
                        "alice",
                        "TI",
                        1L,
                        "Monitor",
                        1,
                        null,
                        1L,
                        new BigDecimal("1000.00"),
                        new BigDecimal("1000.00"),
                        ExpenseType.OPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "COORDINATOR_APPROVAL_UP_TO_2000",
                        null,
                        OffsetDateTime.now().minusHours(1));
        setId(nullActualOrder, 93L);
        nullActualOrder.setRequiredApproverRole(ApproverRole.IT_COORDINATOR);
        nullActualOrder.markBudgetState(BudgetState.RESERVED, OffsetDateTime.now());
        when(orderRepository.findByIdForNoKeyUpdate(93L)).thenReturn(Optional.of(nullActualOrder));

        assertThatThrownBy(
                        () ->
                                orderService.decideApproval(
                                        93L,
                                        new ApprovalDecisionRequest("coord.ti", null, true, "ok")))
                .isInstanceOf(UnprocessableEntityException.class)
                .hasMessageContaining("INDEFINIDO");

        verify(auditService)
                .record(
                        eq(93L),
                        eq("coord.ti"),
                        any(),
                        eq("APPROVAL_DENIED"),
                        eq("INSUFFICIENT_APPROVER_ROLE"),
                        any(),
                        eq(0),
                        eq(0),
                        eq(BigDecimal.ZERO));
    }

    @Test
    void shouldEnforceThreeTierApproverHierarchyCoordinatorManagerDirector() {
        PurchaseOrder directorOrder =
                new PurchaseOrder(
                        "k-dir-tier",
                        "alice",
                        "TI",
                        1L,
                        "Notebook",
                        1,
                        null,
                        1L,
                        new BigDecimal("6200.00"),
                        new BigDecimal("6200.00"),
                        ExpenseType.CAPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "DIRECTOR_APPROVAL_UP_TO_25000",
                        null,
                        OffsetDateTime.now().minusHours(1));
        setId(directorOrder, 94L);
        directorOrder.setRequiredApproverRole(ApproverRole.IT_DIRECTOR);
        directorOrder.markBudgetState(BudgetState.RESERVED, OffsetDateTime.now());
        when(orderRepository.findByIdForNoKeyUpdate(94L)).thenReturn(Optional.of(directorOrder));

        assertThatThrownBy(
                        () ->
                                orderService.decideApproval(
                                        94L,
                                        new ApprovalDecisionRequest(
                                                "coord.ti",
                                                ApproverRole.IT_COORDINATOR,
                                                true,
                                                "try")))
                .isInstanceOf(UnprocessableEntityException.class)
                .hasMessageContaining("IT_DIRECTOR");

        PurchaseOrder managerOrder =
                new PurchaseOrder(
                        "k-mgr-tier",
                        "alice",
                        "TI",
                        1L,
                        "Dock USB",
                        1,
                        null,
                        1L,
                        new BigDecimal("3500.00"),
                        new BigDecimal("3500.00"),
                        ExpenseType.CAPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "MANAGER_APPROVAL_UP_TO_5000",
                        null,
                        OffsetDateTime.now().minusHours(1));
        setId(managerOrder, 91L);
        managerOrder.setRequiredApproverRole(ApproverRole.IT_MANAGER);
        managerOrder.markBudgetState(BudgetState.RESERVED, OffsetDateTime.now());
        when(orderRepository.findByIdForNoKeyUpdate(91L)).thenReturn(Optional.of(managerOrder));

        assertThatThrownBy(
                        () ->
                                orderService.decideApproval(
                                        91L,
                                        new ApprovalDecisionRequest(
                                                "coord.ti",
                                                ApproverRole.IT_COORDINATOR,
                                                true,
                                                "try")))
                .isInstanceOf(UnprocessableEntityException.class)
                .hasMessageContaining("IT_MANAGER");

        Budget budget = new Budget("TI", ExpenseType.CAPEX, new BigDecimal("10000.00"));
        budget.reserve(new BigDecimal("3500.00"));
        PurchaseOrder coordOrder =
                new PurchaseOrder(
                        "k-coord-tier",
                        "alice",
                        "TI",
                        1L,
                        "Monitor",
                        1,
                        null,
                        1L,
                        new BigDecimal("1800.00"),
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "COORDINATOR_APPROVAL_UP_TO_2000",
                        null,
                        OffsetDateTime.now().minusHours(1));
        setId(coordOrder, 92L);
        coordOrder.setRequiredApproverRole(ApproverRole.IT_COORDINATOR);
        coordOrder.markBudgetState(BudgetState.RESERVED, OffsetDateTime.now());
        when(orderRepository.findByIdForNoKeyUpdate(92L)).thenReturn(Optional.of(coordOrder));
        when(budgetRepository.findByDepartmentAndExpenseTypeForUpdate("TI", ExpenseType.CAPEX))
                .thenReturn(Optional.of(budget));
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        PurchaseOrder approved =
                orderService.decideApproval(
                        92L,
                        new ApprovalDecisionRequest(
                                "coord.ti", ApproverRole.IT_COORDINATOR, true, "aprovado"));
        assertThat(approved.getStatus()).isEqualTo(OrderStatus.APPROVED);
        assertThat(approved.getApprovedRole()).isEqualTo(ApproverRole.IT_COORDINATOR);

        Budget mgrBudget = new Budget("TI", ExpenseType.CAPEX, new BigDecimal("10000.00"));
        mgrBudget.reserve(new BigDecimal("1800.00"));
        PurchaseOrder coordOrderForMgr =
                new PurchaseOrder(
                        "k-coord-mgr",
                        "alice",
                        "TI",
                        1L,
                        "Monitor",
                        1,
                        null,
                        1L,
                        new BigDecimal("1800.00"),
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "COORDINATOR_APPROVAL_UP_TO_2000",
                        null,
                        OffsetDateTime.now().minusHours(1));
        setId(coordOrderForMgr, 95L);
        coordOrderForMgr.setRequiredApproverRole(ApproverRole.IT_COORDINATOR);
        coordOrderForMgr.markBudgetState(BudgetState.RESERVED, OffsetDateTime.now());
        when(orderRepository.findByIdForNoKeyUpdate(95L)).thenReturn(Optional.of(coordOrderForMgr));
        when(budgetRepository.findByDepartmentAndExpenseTypeForUpdate("TI", ExpenseType.CAPEX))
                .thenReturn(Optional.of(mgrBudget));

        PurchaseOrder approvedByMgr =
                orderService.decideApproval(
                        95L,
                        new ApprovalDecisionRequest(
                                "mgr.ti", ApproverRole.IT_MANAGER, true, "aprovado mgr"));
        assertThat(approvedByMgr.getStatus()).isEqualTo(OrderStatus.APPROVED);
        assertThat(approvedByMgr.getApprovedRole()).isEqualTo(ApproverRole.IT_MANAGER);
    }
}
