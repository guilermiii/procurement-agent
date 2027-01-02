package com.portfolio.procurement.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderConfirmationPreview;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.repository.SupplierRepository;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class OrderConfirmationPreviewServiceTest {

    private PurchaseOrderRepository orderRepository;
    private SupplierRepository supplierRepository;
    private BudgetRepository budgetRepository;
    private QuoteRepository quoteRepository;
    private CatalogItemRepository catalogItemRepository;
    private InternalInventoryRepository inventoryRepository;
    private OrderService orderService;

    @BeforeEach
    void setUp() {
        orderRepository = mock(PurchaseOrderRepository.class);
        supplierRepository = mock(SupplierRepository.class);
        budgetRepository = mock(BudgetRepository.class);
        quoteRepository = mock(QuoteRepository.class);
        catalogItemRepository = mock(CatalogItemRepository.class);
        inventoryRepository = mock(InternalInventoryRepository.class);
        PolicyService policyService = new PolicyService();
        IdempotencyService idempotencyService = mock(IdempotencyService.class);
        AuditService auditService = mock(AuditService.class);
        Clock clock = Clock.fixed(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC);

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
                        clock);
    }

    @Test
    void singleTurnAutoApprovalDoesNotRequireConfirmation() {
        CatalogItem mouse =
                catalogItem(
                        1L,
                        "mouse sem fio",
                        ItemCategory.PERIPHERAL,
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        mockQuotes(mouse, new BigDecimal("150.00"), 2);
        mockBudget(ExpenseType.OPEX, "10000.00");

        OrderConfirmationPreview preview =
                orderService.previewOrder(
                        new CreateOrderRequest(
                                "alice",
                                "TI",
                                "mouse sem fio",
                                1,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null),
                        false);

        assertEquals(OrderStatus.APPROVED, preview.predictedStatus());
        assertEquals(ExpenseType.OPEX, preview.expenseType());
        assertEquals(new BigDecimal("150.00"), preview.totalAmount());
        assertNull(preview.expectedApproverRole());
        assertFalse(preview.requiresConfirmation());
    }

    @Test
    void multiTurnAutoApprovalRequiresConfirmation() {
        CatalogItem mouse =
                catalogItem(
                        1L,
                        "mouse sem fio",
                        ItemCategory.PERIPHERAL,
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        mockQuotes(mouse, new BigDecimal("150.00"), 2);
        mockBudget(ExpenseType.OPEX, "10000.00");

        OrderConfirmationPreview preview =
                orderService.previewOrder(
                        new CreateOrderRequest(
                                "alice",
                                "TI",
                                "mouse sem fio",
                                1,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null),
                        true);

        assertEquals(OrderStatus.APPROVED, preview.predictedStatus());
        assertTrue(preview.multiTurn());
        assertTrue(preview.requiresConfirmation());
    }

    @Test
    void highValueCapexOrderRequiresConfirmationEvenInSingleTurn() {
        CatalogItem notebook =
                catalogItem(
                        2L,
                        "notebook",
                        ItemCategory.HARDWARE,
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        mockQuotes(notebook, new BigDecimal("6200.00"), 5);
        mockBudget(ExpenseType.CAPEX, "50000.00");

        OrderConfirmationPreview preview =
                orderService.previewOrder(
                        new CreateOrderRequest(
                                "alice",
                                "TI",
                                "notebook",
                                1,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null,
                                "plataforma"),
                        false);

        assertEquals(OrderStatus.PENDING_APPROVAL, preview.predictedStatus());
        assertEquals(ExpenseType.CAPEX, preview.expenseType());
        assertEquals(ApproverRole.IT_DIRECTOR, preview.expectedApproverRole());
        assertEquals(new BigDecimal("6200.00"), preview.totalAmount());
        assertEquals("plataforma", preview.beneficiaryTeam());
        assertEquals("TechCorp A", preview.supplierName());
        assertTrue(preview.requiresConfirmation());
    }

    @Test
    void multipleUnitsBelow500RequireManagerApprovalAndConfirmation() {
        CatalogItem mouse =
                catalogItem(
                        1L,
                        "mouse sem fio",
                        ItemCategory.PERIPHERAL,
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        mockQuotes(mouse, new BigDecimal("150.00"), 2);
        mockBudget(ExpenseType.OPEX, "10000.00");

        OrderConfirmationPreview preview =
                orderService.previewOrder(
                        new CreateOrderRequest(
                                "alice",
                                "TI",
                                "mouse sem fio",
                                2,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null),
                        false);

        assertEquals(OrderStatus.PENDING_APPROVAL, preview.predictedStatus());
        assertEquals(ApproverRole.IT_COORDINATOR, preview.expectedApproverRole());
        assertEquals("MULTIPLE_UNITS_REQUIRE_APPROVAL", preview.ruleTriggered());
        assertEquals(new BigDecimal("300.00"), preview.totalAmount());
        assertTrue(preview.requiresConfirmation());
    }

    @Test
    void rejectedOrderDoesNotRequireConfirmation() {
        when(catalogItemRepository.findByNormalizedItemName("item-inexistente"))
                .thenReturn(Optional.empty());

        OrderConfirmationPreview preview =
                orderService.previewOrder(
                        new CreateOrderRequest(
                                "alice",
                                "TI",
                                "item-inexistente",
                                1,
                                null,
                                null,
                                null,
                                null,
                                null,
                                null),
                        true);

        assertEquals(OrderStatus.REJECTED, preview.predictedStatus());
        assertEquals(OrderService.RULE_CATALOG_ITEM_NOT_FOUND, preview.ruleTriggered());
        assertFalse(preview.requiresConfirmation());
    }

    @Test
    void confirmRejectsNullSupplierIdAndDivergentPreviewBindingsWith409() {
        CatalogItem mouse =
                catalogItem(
                        1L,
                        "mouse sem fio",
                        ItemCategory.PERIPHERAL,
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        mockQuotes(mouse, new BigDecimal("150.00"), 2);
        mockBudget(ExpenseType.OPEX, "10000.00");

        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice", "TI", "mouse sem fio", 1, null, null, null, 0, 0, BigDecimal.ZERO);

        ConflictException nullSupplierEx =
                assertThrows(
                        ConflictException.class,
                        () ->
                                orderService.confirmOrderForAgent(
                                        "k-null-sup",
                                        req,
                                        "h-null-sup",
                                        new OrderService.ExpectedPreview(
                                                new BigDecimal("150.00"),
                                                new BigDecimal("150.00"),
                                                null)));
        assertEquals("PREVIEW_SUPPLIER_CHANGED", nullSupplierEx.getRuleTriggered());

        ConflictException expenseTypeEx =
                assertThrows(
                        ConflictException.class,
                        () ->
                                orderService.confirmOrderForAgent(
                                        "k-exp",
                                        req,
                                        "h-exp",
                                        new OrderService.ExpectedPreview(
                                                new BigDecimal("150.00"),
                                                new BigDecimal("150.00"),
                                                10L,
                                                ExpenseType.CAPEX,
                                                null,
                                                OrderStatus.APPROVED,
                                                2)));
        assertEquals("PREVIEW_EXPENSE_TYPE_CHANGED", expenseTypeEx.getRuleTriggered());

        ConflictException deliveryEx =
                assertThrows(
                        ConflictException.class,
                        () ->
                                orderService.confirmOrderForAgent(
                                        "k-del",
                                        req,
                                        "h-del",
                                        new OrderService.ExpectedPreview(
                                                new BigDecimal("150.00"),
                                                new BigDecimal("150.00"),
                                                10L,
                                                ExpenseType.OPEX,
                                                null,
                                                OrderStatus.APPROVED,
                                                1)));
        assertEquals("PREVIEW_DELIVERY_CHANGED", deliveryEx.getRuleTriggered());

        ConflictException statusEx =
                assertThrows(
                        ConflictException.class,
                        () ->
                                orderService.confirmOrderForAgent(
                                        "k-status",
                                        req,
                                        "h-status",
                                        new OrderService.ExpectedPreview(
                                                new BigDecimal("150.00"),
                                                new BigDecimal("150.00"),
                                                10L,
                                                ExpenseType.OPEX,
                                                null,
                                                OrderStatus.PENDING_APPROVAL,
                                                2)));
        assertEquals("PREVIEW_STATUS_CHANGED", statusEx.getRuleTriggered());

        ConflictException approverEx =
                assertThrows(
                        ConflictException.class,
                        () ->
                                orderService.confirmOrderForAgent(
                                        "k-role",
                                        req,
                                        "h-role",
                                        new OrderService.ExpectedPreview(
                                                new BigDecimal("150.00"),
                                                new BigDecimal("150.00"),
                                                10L,
                                                ExpenseType.OPEX,
                                                ApproverRole.IT_MANAGER,
                                                OrderStatus.APPROVED,
                                                2)));
        assertEquals("PREVIEW_APPROVER_CHANGED", approverEx.getRuleTriggered());
    }

    @Test
    void agentCreateOrderRejectsNonexistentSupplierWithout404AligningWithPreview() {
        CatalogItem mouse =
                catalogItem(
                        1L,
                        "mouse sem fio",
                        ItemCategory.PERIPHERAL,
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        when(catalogItemRepository.findByNormalizedItemName("mouse sem fio"))
                .thenReturn(Optional.of(mouse));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        any(), any(), any(Integer.class)))
                .thenReturn(List.of());
        when(supplierRepository.findById(999L)).thenReturn(Optional.empty());
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice", "TI", "mouse sem fio", 1, 999L, null, null, 0, 0, BigDecimal.ZERO);

        OrderConfirmationPreview preview = orderService.previewOrder(req, false);
        assertEquals(OrderStatus.REJECTED, preview.predictedStatus());
        assertEquals("QUOTE_NOT_FOUND_FOR_SUPPLIER", preview.ruleTriggered());

        OrderService.CreateOrderResult result =
                orderService.createOrderForAgent("k-miss-sup", req, "h-miss-sup");
        assertEquals(OrderStatus.REJECTED, result.order().getStatus());
        assertEquals("QUOTE_NOT_FOUND_FOR_SUPPLIER", result.order().getRuleTriggered());
    }

    @Test
    void previewReusesActiveQuotesWithoutCallingSupplierRepositoryForActiveQuotedSupplier() {
        CatalogItem mouse =
                catalogItem(
                        1L,
                        "mouse sem fio",
                        ItemCategory.PERIPHERAL,
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        mockQuotes(mouse, new BigDecimal("150.00"), 2);
        mockBudget(ExpenseType.OPEX, "10000.00");

        OrderConfirmationPreview preview =
                orderService.previewOrder(
                        new CreateOrderRequest(
                                "alice",
                                "TI",
                                "mouse sem fio",
                                1,
                                10L,
                                null,
                                null,
                                0,
                                0,
                                BigDecimal.ZERO),
                        false);

        assertEquals(OrderStatus.APPROVED, preview.predictedStatus());
        assertEquals(10L, preview.supplierId());
        org.mockito.Mockito.verify(supplierRepository, org.mockito.Mockito.never()).findById(any());
        org.mockito.Mockito.verify(quoteRepository, org.mockito.Mockito.never())
                .findBySupplierIdAndCatalogItemId(any(), any());
    }

    @Test
    void previewPreservesSupplierBlockedPrecedenceWhenFewerThanThreeQuotes() {
        CatalogItem mouse =
                catalogItem(
                        1L,
                        "mouse sem fio",
                        ItemCategory.PERIPHERAL,
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        Supplier blocked = new Supplier("BlockedCorp", SupplierStatus.BLOCKED);
        setId(blocked, 77L);
        when(catalogItemRepository.findByNormalizedItemName("mouse sem fio"))
                .thenReturn(Optional.of(mouse));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        any(), any(), any(Integer.class)))
                .thenReturn(List.of());
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(1L, SupplierStatus.ACTIVE))
                .thenReturn(List.of());
        when(supplierRepository.findById(77L)).thenReturn(Optional.of(blocked));

        OrderConfirmationPreview preview =
                orderService.previewOrder(
                        new CreateOrderRequest(
                                "alice",
                                "TI",
                                "mouse sem fio",
                                1,
                                77L,
                                null,
                                null,
                                0,
                                0,
                                BigDecimal.ZERO),
                        false);

        assertEquals(OrderStatus.REJECTED, preview.predictedStatus());
        assertEquals("SUPPLIER_BLOCKED", preview.ruleTriggered());
        org.mockito.Mockito.verify(quoteRepository, org.mockito.Mockito.never())
                .findBySupplierIdAndCatalogItemId(any(), any());
    }

    private void mockQuotes(CatalogItem item, BigDecimal bestPrice, int deliveryDays) {
        when(catalogItemRepository.findByNormalizedItemName(item.getItemName()))
                .thenReturn(Optional.of(item));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        any(), any(), any(Integer.class)))
                .thenReturn(List.of());
        Supplier s1 = supplier(10L, "TechCorp A");
        Supplier s2 = supplier(11L, "TechCorp B");
        Supplier s3 = supplier(12L, "TechCorp C");
        Quote q1 = new Quote(s1, item, item.getItemName(), bestPrice, deliveryDays);
        Quote q2 =
                new Quote(s2, item, item.getItemName(), bestPrice.add(new BigDecimal("50.00")), 3);
        Quote q3 =
                new Quote(s3, item, item.getItemName(), bestPrice.add(new BigDecimal("100.00")), 4);
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(
                        item.getId(), SupplierStatus.ACTIVE))
                .thenReturn(List.of(q1, q2, q3));
        when(orderRepository.sumRecentSpend24h(anyString(), any())).thenReturn(BigDecimal.ZERO);
    }

    private void mockBudget(ExpenseType expenseType, String total) {
        Budget budget = new Budget("TI", expenseType, new BigDecimal(total));
        when(budgetRepository.findByDepartmentIgnoreCaseAndExpenseType("TI", expenseType))
                .thenReturn(Optional.of(budget));
        when(budgetRepository.findByDepartmentAndExpenseTypeForUpdate("TI", expenseType))
                .thenReturn(Optional.of(budget));
    }

    private static CatalogItem catalogItem(
            Long id,
            String name,
            ItemCategory category,
            BillingCycle cycle,
            DataClassification classification,
            boolean sanctioned) {
        CatalogItem item =
                new CatalogItem(name, category, name + "-cap", cycle, classification, sanctioned);
        setId(item, id);
        return item;
    }

    private static Supplier supplier(Long id, String name) {
        Supplier supplier = new Supplier(name, SupplierStatus.ACTIVE);
        setId(supplier, id);
        return supplier;
    }

    private static void setId(Object entity, Long id) {
        try {
            Field field = entity.getClass().getDeclaredField("id");
            field.setAccessible(true);
            field.set(entity, id);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
