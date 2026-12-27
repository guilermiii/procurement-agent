package com.portfolio.procurement.service;

import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class PolicyServiceTest {

    private final PolicyService policyService = new PolicyService();

    @Test
    void shouldAutoApproveSingleUnitUpTo500WithThreeQuotes() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));

        var decision = policyService.evaluate("TI", supplier, budget, new BigDecimal("500.00"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.APPROVED);
        assertThat(decision.ruleTriggered()).isEqualTo("AUTO_APPROVAL_UP_TO_500");
    }

    @Test
    void shouldRequireHumanApprovalWhenQuantityGreaterThanOneEvenUpTo500() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));

        var decision = policyService.evaluate("TI", supplier, budget, new BigDecimal("300.00"), 2, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(decision.ruleTriggered()).isEqualTo("MULTIPLE_UNITS_REQUIRE_HUMAN_APPROVAL");
    }

    @Test
    void shouldRejectWhenFewerThanThreeActiveQuotesRegardlessOfValue() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));

        var decision = policyService.evaluate("TI", supplier, budget, new BigDecimal("200.00"), 1, 2L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("MINIMUM_THREE_QUOTES_REQUIRED");
    }

    @Test
    void shouldRequireHumanApprovalAbove500() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));

        var decision = policyService.evaluate("TI", supplier, budget, new BigDecimal("500.01"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(decision.ruleTriggered()).isEqualTo("HUMAN_APPROVAL_UP_TO_5000");
    }

    @Test
    void shouldRequireHumanApprovalAt5000ExactBoundary() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));

        var decision = policyService.evaluate("TI", supplier, budget, new BigDecimal("5000.00"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
    }

    @Test
    void shouldRejectAbove5000() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));

        var decision = policyService.evaluate("TI", supplier, budget, new BigDecimal("5000.01"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("EXCEEDS_MAX_LIMIT");
    }

    @Test
    void shouldRejectBlockedSupplier() {
        Supplier supplier = new Supplier("BadVendor", SupplierStatus.BLOCKED);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));

        var decision = policyService.evaluate("TI", supplier, budget, new BigDecimal("100.00"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("SUPPLIER_BLOCKED");
    }

    @Test
    void shouldRejectInsufficientBudget() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", new BigDecimal("400.00"));

        var decision = policyService.evaluate("TI", supplier, budget, new BigDecimal("450.00"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("INSUFFICIENT_BUDGET");
    }

    @Test
    void shouldRejectDepartmentDifferentFromTI() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", new BigDecimal("10000.00"));

        var decision = policyService.evaluate("Financeiro", supplier, budget, new BigDecimal("100.00"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("DEPARTMENT_NOT_ALLOWED");
    }
}
