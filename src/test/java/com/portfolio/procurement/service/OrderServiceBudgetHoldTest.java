package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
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

@ExtendWith(MockitoExtension.class)
class OrderServiceBudgetHoldTest {

    @Mock private PurchaseOrderRepository orderRepository;
    @Mock private SupplierRepository supplierRepository;
    @Mock private BudgetRepository budgetRepository;
    @Mock private QuoteRepository quoteRepository;
    @Mock private CatalogItemRepository catalogItemRepository;
    @Mock private InternalInventoryRepository inventoryRepository;
    @Mock private IdempotencyService idempotencyService;
    @Mock private AuditService auditService;

    private Clock fixedClock;
    private OrderService orderService;

    @BeforeEach
    void setUp() {
        fixedClock = Clock.fixed(Instant.parse("2026-12-27T12:00:00Z"), ZoneOffset.UTC);
        orderService =
                new OrderService(
                        orderRepository,
                        supplierRepository,
                        budgetRepository,
                        quoteRepository,
                        catalogItemRepository,
                        inventoryRepository,
                        new PolicyService(),
                        idempotencyService,
                        auditService,
                        fixedClock,
                        Duration.ofHours(24));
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
    void shouldSetHoldExpiresAtWhenOrderIsPendingApprovalWithReservation() {
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice",
                        "TI",
                        "Monitor 27",
                        1,
                        null,
                        null,
                        "need monitor",
                        0,
                        0,
                        BigDecimal.ZERO);

        CatalogItem item =
                new CatalogItem(
                        "Monitor 27",
                        ItemCategory.HARDWARE,
                        "display",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(item, 1L);

        Supplier s1 = new Supplier("S1", SupplierStatus.ACTIVE);
        setId(s1, 1L);
        Supplier s2 = new Supplier("S2", SupplierStatus.ACTIVE);
        setId(s2, 2L);
        Supplier s3 = new Supplier("S3", SupplierStatus.ACTIVE);
        setId(s3, 3L);

        Quote q1 = new Quote(s1, item, "Monitor 27", new BigDecimal("1500.00"), 5);
        Quote q2 = new Quote(s2, item, "Monitor 27", new BigDecimal("1600.00"), 5);
        Quote q3 = new Quote(s3, item, "Monitor 27", new BigDecimal("1700.00"), 5);

        Budget budget = new Budget("TI", ExpenseType.CAPEX, new BigDecimal("50000.00"));

        when(idempotencyService.computeHash(req)).thenReturn("hash");
        when(idempotencyService.findAndValidate("k-pending", "hash")).thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("Monitor 27"))
                .thenReturn(Optional.of(item));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        any(), any(), any(Integer.class)))
                .thenReturn(List.of());
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(1L, SupplierStatus.ACTIVE))
                .thenReturn(List.of(q1, q2, q3));
        when(budgetRepository.findByDepartmentAndExpenseTypeForUpdate(
                        PolicyService.ALLOWED_DEPARTMENT, ExpenseType.CAPEX))
                .thenReturn(Optional.of(budget));
        when(orderRepository.sumRecentSpend24h(any(), any())).thenReturn(BigDecimal.ZERO);
        when(orderRepository.save(any(PurchaseOrder.class)))
                .thenAnswer(
                        inv -> {
                            PurchaseOrder po = inv.getArgument(0);
                            setId(po, 100L);
                            return po;
                        });

        OrderService.CreateOrderResult result = orderService.createOrder("k-pending", req);

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(result.order().getBudgetState()).isEqualTo(BudgetState.RESERVED);
        assertThat(result.order().getHoldExpiresAt())
                .isEqualTo(OffsetDateTime.parse("2026-12-28T12:00:00Z"));
    }

    @Test
    void shouldKeepHoldExpiresAtNullWhenOrderIsAutoApproved() {
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "alice", "TI", "Mouse", 1, null, null, "need mouse", 0, 0, BigDecimal.ZERO);

        CatalogItem item =
                new CatalogItem(
                        "Mouse",
                        ItemCategory.PERIPHERAL,
                        "mouse",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(item, 2L);

        Supplier s1 = new Supplier("S1", SupplierStatus.ACTIVE);
        setId(s1, 1L);
        Supplier s2 = new Supplier("S2", SupplierStatus.ACTIVE);
        setId(s2, 2L);
        Supplier s3 = new Supplier("S3", SupplierStatus.ACTIVE);
        setId(s3, 3L);

        Quote q1 = new Quote(s1, item, "Mouse", new BigDecimal("150.00"), 3);
        Quote q2 = new Quote(s2, item, "Mouse", new BigDecimal("160.00"), 3);
        Quote q3 = new Quote(s3, item, "Mouse", new BigDecimal("170.00"), 3);

        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("50000.00"));

        when(idempotencyService.computeHash(req)).thenReturn("hash-auto");
        when(idempotencyService.findAndValidate("k-auto", "hash-auto"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.findByNormalizedItemName("Mouse")).thenReturn(Optional.of(item));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        any(), any(), any(Integer.class)))
                .thenReturn(List.of());
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(2L, SupplierStatus.ACTIVE))
                .thenReturn(List.of(q1, q2, q3));
        when(budgetRepository.findByDepartmentAndExpenseTypeForUpdate(
                        PolicyService.ALLOWED_DEPARTMENT, ExpenseType.OPEX))
                .thenReturn(Optional.of(budget));
        when(orderRepository.sumRecentSpend24h(any(), any())).thenReturn(BigDecimal.ZERO);
        when(orderRepository.save(any(PurchaseOrder.class)))
                .thenAnswer(
                        inv -> {
                            PurchaseOrder po = inv.getArgument(0);
                            setId(po, 101L);
                            return po;
                        });

        OrderService.CreateOrderResult result = orderService.createOrder("k-auto", req);

        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.APPROVED);
        assertThat(result.order().getHoldExpiresAt()).isNull();
    }

    @Test
    void shouldRejectApprovalWithConflictWhenOrderIsAlreadyExpiredByTtl() {
        PurchaseOrder expired =
                new PurchaseOrder(
                        "k-exp",
                        "alice",
                        "TI",
                        1L,
                        "Monitor",
                        1,
                        10,
                        1L,
                        new BigDecimal("1500.00"),
                        new BigDecimal("1500.00"),
                        ExpenseType.OPEX,
                        OrderStatus.REJECTED,
                        OrderService.RULE_BUDGET_HOLD_EXPIRED,
                        BudgetHoldExpirationJob.EXPIRATION_REASON,
                        OffsetDateTime.now(fixedClock).minusHours(25));
        setId(expired, 200L);
        expired.markBudgetState(BudgetState.RELEASED);

        when(orderRepository.findByIdForNoKeyUpdate(200L)).thenReturn(Optional.of(expired));

        ApprovalDecisionRequest rejectReq =
                new ApprovalDecisionRequest("bob", ApproverRole.IT_MANAGER, false, "late");
        assertThatThrownBy(() -> orderService.decideApproval(200L, rejectReq))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void shouldRejectApprovalWithConflictWhenPendingOrderHoldAlreadyPassedTtl() {
        OffsetDateTime now = OffsetDateTime.now(fixedClock);
        PurchaseOrder overdue =
                new PurchaseOrder(
                        "k-overdue",
                        "alice",
                        "TI",
                        1L,
                        "Monitor",
                        1,
                        10,
                        1L,
                        new BigDecimal("1500.00"),
                        new BigDecimal("1500.00"),
                        ExpenseType.OPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "REQUIRES_IT_MANAGER_APPROVAL",
                        "waiting",
                        now.minusHours(25));
        setId(overdue, 201L);
        overdue.markBudgetState(BudgetState.RESERVED);
        overdue.setHoldExpiresAt(now);

        when(orderRepository.findByIdForNoKeyUpdate(201L)).thenReturn(Optional.of(overdue));

        ApprovalDecisionRequest approveReq =
                new ApprovalDecisionRequest("bob", ApproverRole.IT_MANAGER, true, "ok");
        assertThatThrownBy(() -> orderService.decideApproval(201L, approveReq))
                .isInstanceOf(ConflictException.class);
    }
}
