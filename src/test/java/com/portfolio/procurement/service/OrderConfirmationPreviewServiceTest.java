package com.portfolio.procurement.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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
        assertEquals(ApproverRole.IT_MANAGER, preview.expectedApproverRole());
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
