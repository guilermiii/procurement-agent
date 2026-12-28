package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.BudgetState;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Clock;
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
class BudgetHoldExpirationJobTest {

    @Mock private PurchaseOrderRepository orderRepository;
    @Mock private BudgetRepository budgetRepository;
    @Mock private AuditService auditService;

    private Clock fixedClock;
    private BudgetHoldExpirationJob job;

    @BeforeEach
    void setUp() {
        fixedClock = Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC);
        job =
                new BudgetHoldExpirationJob(
                        orderRepository, budgetRepository, auditService, fixedClock, true, 50);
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
    void shouldReleaseReservationMarkRejectedAndAuditExpiredHold() {
        OffsetDateTime now = OffsetDateTime.now(fixedClock);
        PurchaseOrder expiredOrder =
                new PurchaseOrder(
                        "k-exp-1",
                        "alice",
                        "TI",
                        1L,
                        "Monitor",
                        2,
                        10,
                        10L,
                        new BigDecimal("1000.00"),
                        new BigDecimal("2000.00"),
                        ExpenseType.OPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "REQUIRES_IT_MANAGER_APPROVAL",
                        "Aguardando aprovacao",
                        now.minusHours(25));
        setId(expiredOrder, 42L);
        expiredOrder.markBudgetState(BudgetState.RESERVED);
        expiredOrder.setHoldExpiresAt(now.minusHours(1));

        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("10000.00"));
        budget.reserve(new BigDecimal("2000.00"));

        when(orderRepository.findExpiredHoldsForUpdateSkipLocked(now, 50))
                .thenReturn(List.of(expiredOrder));
        when(budgetRepository.findByDepartmentAndExpenseTypeForUpdate(
                        PolicyService.ALLOWED_DEPARTMENT, ExpenseType.OPEX))
                .thenReturn(Optional.of(budget));

        int count = job.expireDueHolds();

        assertThat(count).isEqualTo(1);
        assertThat(expiredOrder.getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(expiredOrder.getBudgetState()).isEqualTo(BudgetState.RELEASED);
        assertThat(expiredOrder.getRejectionReason())
                .isEqualTo(BudgetHoldExpirationJob.EXPIRATION_REASON);
        assertThat(expiredOrder.getRuleTriggered())
                .isEqualTo(OrderService.RULE_BUDGET_HOLD_EXPIRED);

        assertThat(budget.getReservedBudget()).isEqualByComparingTo("0.00");
        assertThat(budget.getAvailableBudget()).isEqualByComparingTo("10000.00");
        assertThat(
                        budget.getReservedBudget()
                                .add(budget.getSpentBudget())
                                .add(budget.getAvailableBudget()))
                .isEqualByComparingTo(budget.getTotalBudget());

        verify(budgetRepository).save(budget);
        verify(orderRepository).save(expiredOrder);
        verify(auditService)
                .record(
                        eq(42L),
                        eq(BudgetHoldExpirationJob.SYSTEM_REQUESTER),
                        eq(10L),
                        eq(BudgetHoldExpirationJob.DECISION_EXPIRED),
                        eq(OrderService.RULE_BUDGET_HOLD_EXPIRED),
                        eq(BudgetHoldExpirationJob.EXPIRATION_REASON),
                        eq(0),
                        eq(0),
                        eq(BigDecimal.ZERO));
    }

    @Test
    void shouldDoNothingWhenJobIsDisabled() {
        BudgetHoldExpirationJob disabledJob =
                new BudgetHoldExpirationJob(
                        orderRepository, budgetRepository, auditService, fixedClock, false, 50);

        int count = disabledJob.expireDueHolds();

        assertThat(count).isZero();
        verify(orderRepository, never()).findExpiredHoldsForUpdateSkipLocked(any(), eq(50));
    }
}
