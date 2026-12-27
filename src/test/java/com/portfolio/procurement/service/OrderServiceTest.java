package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.repository.SupplierRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    @Mock
    private PurchaseOrderRepository orderRepository;
    @Mock
    private SupplierRepository supplierRepository;
    @Mock
    private BudgetRepository budgetRepository;
    @Mock
    private QuoteRepository quoteRepository;
    @Spy
    private PolicyService policyService = new PolicyService();
    @Mock
    private IdempotencyService idempotencyService;
    @Mock
    private AuditService auditService;

    @InjectMocks
    private OrderService orderService;

    @Test
    void shouldReturnExistingOrderWhenIdempotencyKeyMatches() {
        CreateOrderRequest req = new CreateOrderRequest(
                "gui", "TI", "Mouse", 2, 1L, new BigDecimal("300.00"), "ok", 10, 5, BigDecimal.ZERO);
        PurchaseOrder existing = new PurchaseOrder(
                "key-1", "gui", "TI", "Mouse", 2, 1L, new BigDecimal("300.00"), OrderStatus.APPROVED, null);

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
    void shouldThrowConflictOnDivergentPayloadForSameIdempotencyKey() {
        CreateOrderRequest req = new CreateOrderRequest(
                "gui", "TI", "Monitor", 1, 1L, new BigDecimal("1800.00"), "ok", 0, 0, BigDecimal.ZERO);

        when(idempotencyService.computeHash(req)).thenReturn("hash-new");
        when(idempotencyService.findAndValidate("key-1", "hash-new"))
                .thenThrow(new ConflictException("Idempotency-Key ja utilizada com payload diferente"));

        assertThatThrownBy(() -> orderService.createOrder("key-1", req))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void shouldDebitBudgetOnceOnHumanApprovalAndBeIdempotentOnDuplicateApproval() {
        PurchaseOrder order = new PurchaseOrder(
                "key-2", "gui", "TI", "Monitor", 1, 1L, new BigDecimal("1800.00"), OrderStatus.PENDING_APPROVAL, null);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));
        ApprovalDecisionRequest approveReq = new ApprovalDecisionRequest("gestor", true, "Aprovado");

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(budgetRepository.findByDepartmentForUpdate("TI")).thenReturn(Optional.of(budget));
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        PurchaseOrder first = orderService.decideApproval(1L, approveReq);
        assertThat(first.getStatus()).isEqualTo(OrderStatus.APPROVED);
        assertThat(first.isBudgetDebited()).isTrue();
        assertThat(budget.getAvailableBudget()).isEqualByComparingTo("8200.00");

        // Second approval click must NOT debit budget again
        PurchaseOrder second = orderService.decideApproval(1L, approveReq);
        assertThat(second.getStatus()).isEqualTo(OrderStatus.APPROVED);
        assertThat(budget.getAvailableBudget()).isEqualByComparingTo("8200.00");

        verify(budgetRepository).save(eq(budget));
    }

    @Test
    void shouldAutoApproveAndDebitBudgetForOrderUpTo500() {
        CreateOrderRequest req = new CreateOrderRequest(
                "gui", "TI", "Mouse", 1, 1L, new BigDecimal("300.00"), "menor preco", 100, 40, new BigDecimal("0.0002"));
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));

        when(idempotencyService.computeHash(req)).thenReturn("hash-3");
        when(idempotencyService.findAndValidate("key-3", "hash-3")).thenReturn(Optional.empty());
        when(supplierRepository.findById(1L)).thenReturn(Optional.of(supplier));
        when(budgetRepository.findByDepartmentForUpdate("TI")).thenReturn(Optional.of(budget));
        when(quoteRepository.countByItemNameIgnoreCaseAndSupplierStatus("Mouse", SupplierStatus.ACTIVE)).thenReturn(3L);
        when(orderRepository.save(any(PurchaseOrder.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderService.CreateOrderResult result = orderService.createOrder("key-3", req);

        assertThat(result.created()).isTrue();
        assertThat(result.order().getStatus()).isEqualTo(OrderStatus.APPROVED);
        assertThat(result.order().isBudgetDebited()).isTrue();
        assertThat(budget.getAvailableBudget()).isEqualByComparingTo("9700.00");
        verify(auditService).record(any(), eq("gui"), any(), eq("APPROVED"), eq("AUTO_APPROVAL_UP_TO_500"),
                eq("menor preco"), eq(100), eq(40), eq(new BigDecimal("0.0002")));
    }
}
