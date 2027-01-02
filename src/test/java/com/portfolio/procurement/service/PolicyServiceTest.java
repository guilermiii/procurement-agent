package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class PolicyServiceTest {

    private final PolicyService policyService = new PolicyService();

    @Test
    void shouldAutoApproveSingleUnitUpTo500WithThreeQuotes() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"));

        var decision =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("500.00"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.APPROVED);
        assertThat(decision.requiredApproverRole()).isNull();
        assertThat(decision.ruleTriggered()).isEqualTo("AUTO_APPROVAL_UP_TO_500");
    }

    @Test
    void shouldRequireCoordinatorApprovalWhenQuantityGreaterThanOneEvenUpTo500() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"));

        var decision =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("300.00"), 2, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(decision.requiredApproverRole()).isEqualTo(ApproverRole.IT_COORDINATOR);
        assertThat(decision.ruleTriggered()).isEqualTo("MULTIPLE_UNITS_REQUIRE_APPROVAL");
    }

    @Test
    void shouldRejectWhenFewerThanThreeActiveQuotesRegardlessOfValue() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"));

        var decision =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("200.00"), 1, 2L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("MINIMUM_THREE_QUOTES_REQUIRED");
    }

    @Test
    void shouldRequireCoordinatorApprovalBetween500And2000() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"));

        var decision =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("500.01"), 1, 3L);
        assertThat(decision.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(decision.requiredApproverRole()).isEqualTo(ApproverRole.IT_COORDINATOR);
        assertThat(decision.ruleTriggered()).isEqualTo("COORDINATOR_APPROVAL_UP_TO_2000");

        var atBoundary =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("2000.00"), 1, 3L);
        assertThat(atBoundary.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(atBoundary.requiredApproverRole()).isEqualTo(ApproverRole.IT_COORDINATOR);
        assertThat(atBoundary.ruleTriggered()).isEqualTo("COORDINATOR_APPROVAL_UP_TO_2000");
    }

    @Test
    void shouldRequireManagerApprovalBetween2000And5000() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"));

        var decision =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("2000.01"), 1, 3L);
        assertThat(decision.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(decision.requiredApproverRole()).isEqualTo(ApproverRole.IT_MANAGER);
        assertThat(decision.ruleTriggered()).isEqualTo("MANAGER_APPROVAL_UP_TO_5000");

        var atBoundary =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("5000.00"), 1, 3L);
        assertThat(atBoundary.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(atBoundary.requiredApproverRole()).isEqualTo(ApproverRole.IT_MANAGER);
    }

    @Test
    void shouldRequireDirectorApprovalBetween5000And25000() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.CAPEX, new BigDecimal("50000.00"));

        var decision =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("5000.01"), 1, 3L);
        assertThat(decision.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(decision.requiredApproverRole()).isEqualTo(ApproverRole.IT_DIRECTOR);
        assertThat(decision.ruleTriggered()).isEqualTo("DIRECTOR_APPROVAL_UP_TO_25000");

        var atBoundary =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("25000.00"), 1, 3L);
        assertThat(atBoundary.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(atBoundary.requiredApproverRole()).isEqualTo(ApproverRole.IT_DIRECTOR);
    }

    @Test
    void shouldRejectAbove25000() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.CAPEX, new BigDecimal("50000.00"));

        var decision =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("25000.01"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("EXCEEDS_MAX_LIMIT");
    }

    @Test
    void shouldEscalateAndRejectOnAntiSplit24hWindow() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.CAPEX, new BigDecimal("50000.00"));

        // cumulative 300 + 300 = 600 > 500 -> IT_COORDINATOR
        var toCoordinator =
                policyService.evaluateWithDoA(
                        "TI",
                        supplier,
                        budget,
                        new BigDecimal("300.00"),
                        new BigDecimal("300.00"),
                        1,
                        3L);
        assertThat(toCoordinator.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(toCoordinator.requiredApproverRole()).isEqualTo(ApproverRole.IT_COORDINATOR);
        assertThat(toCoordinator.ruleTriggered()).isEqualTo("ANTI_SPLIT_24H_THRESHOLD_EXCEEDED");

        // cumulative 1600 + 400 = 2000 == COORDINATOR_APPROVAL_LIMIT -> IT_COORDINATOR
        var atCoordinatorLimit =
                policyService.evaluateWithDoA(
                        "TI",
                        supplier,
                        budget,
                        new BigDecimal("400.00"),
                        new BigDecimal("1600.00"),
                        1,
                        3L);
        assertThat(atCoordinatorLimit.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(atCoordinatorLimit.requiredApproverRole())
                .isEqualTo(ApproverRole.IT_COORDINATOR);
        assertThat(atCoordinatorLimit.ruleTriggered())
                .isEqualTo("ANTI_SPLIT_24H_THRESHOLD_EXCEEDED");

        // cumulative 1600.01 + 400 = 2000.01 > 2000 -> IT_MANAGER
        var toManager =
                policyService.evaluateWithDoA(
                        "TI",
                        supplier,
                        budget,
                        new BigDecimal("400.00"),
                        new BigDecimal("1600.01"),
                        1,
                        3L);
        assertThat(toManager.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(toManager.requiredApproverRole()).isEqualTo(ApproverRole.IT_MANAGER);
        assertThat(toManager.ruleTriggered())
                .isEqualTo("ANTI_SPLIT_24H_MANAGER_THRESHOLD_EXCEEDED");

        // cumulative 5000 + 5000 = 10000 -> IT_DIRECTOR
        var toDirector =
                policyService.evaluateWithDoA(
                        "TI",
                        supplier,
                        budget,
                        new BigDecimal("5000.00"),
                        new BigDecimal("5000.00"),
                        1,
                        3L);
        assertThat(toDirector.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(toDirector.requiredApproverRole()).isEqualTo(ApproverRole.IT_DIRECTOR);
        assertThat(toDirector.ruleTriggered())
                .isEqualTo("ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED");

        // cumulative 25000 + 5000 = 30000 > 25000 -> REJECTED
        var rejected =
                policyService.evaluateWithDoA(
                        "TI",
                        supplier,
                        budget,
                        new BigDecimal("5000.00"),
                        new BigDecimal("25000.00"),
                        1,
                        3L);
        assertThat(rejected.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(rejected.ruleTriggered()).isEqualTo("ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED");
    }

    @Test
    void shouldCalculateTcvAndClassifyCapexVsOpex() {
        assertThat(policyService.calculateTcv(new BigDecimal("100.00"), BillingCycle.MONTHLY, 2))
                .isEqualByComparingTo("2400.00");
        assertThat(policyService.calculateTcv(new BigDecimal("150.00"), BillingCycle.ONE_TIME, 1))
                .isEqualByComparingTo("150.00");

        assertThat(
                        policyService.classifyExpenseType(
                                ItemCategory.HARDWARE, new BigDecimal("1200.00")))
                .isEqualTo(ExpenseType.CAPEX);
        assertThat(
                        policyService.classifyExpenseType(
                                ItemCategory.HARDWARE, new BigDecimal("1199.99")))
                .isEqualTo(ExpenseType.OPEX);
        assertThat(
                        policyService.classifyExpenseType(
                                ItemCategory.PERIPHERAL, new BigDecimal("1500.00")))
                .isEqualTo(ExpenseType.OPEX);
        assertThat(policyService.classifyExpenseType(ItemCategory.SAAS, new BigDecimal("5000.00")))
                .isEqualTo(ExpenseType.OPEX);
    }

    @Test
    void shouldEnforceInfosecComplianceInUtc() {
        LocalDate today = LocalDate.of(2026, 12, 27);
        Supplier certifiedWithDpa = new Supplier("Sec", SupplierStatus.ACTIVE, true, today, true);
        Supplier certifiedNoDpa = new Supplier("NoDpa", SupplierStatus.ACTIVE, true, today, false);
        Supplier expired =
                new Supplier("Exp", SupplierStatus.ACTIVE, true, today.minusDays(1), true);

        assertThat(
                        policyService.isInfosecCompliant(
                                certifiedWithDpa,
                                ItemCategory.SAAS,
                                DataClassification.RESTRICTED_PII,
                                today))
                .isTrue();
        assertThat(
                        policyService.isInfosecCompliant(
                                certifiedNoDpa,
                                ItemCategory.SAAS,
                                DataClassification.RESTRICTED_PII,
                                today))
                .isFalse();
        assertThat(
                        policyService.isInfosecCompliant(
                                certifiedNoDpa,
                                ItemCategory.SAAS,
                                DataClassification.CONFIDENTIAL,
                                today))
                .isTrue();
        assertThat(
                        policyService.isInfosecCompliant(
                                expired,
                                ItemCategory.CLOUD,
                                DataClassification.CONFIDENTIAL,
                                today))
                .isFalse();
        assertThat(
                        policyService.isInfosecCompliant(
                                expired,
                                ItemCategory.HARDWARE,
                                DataClassification.RESTRICTED_PII,
                                today))
                .isTrue();
    }

    @Test
    void shouldRejectBlockedSupplier() {
        Supplier supplier = new Supplier("BadVendor", SupplierStatus.BLOCKED);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"));

        var decision =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("100.00"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("SUPPLIER_BLOCKED");
    }

    @Test
    void shouldRejectInsufficientBudget() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("400.00"));

        var decision =
                policyService.evaluate("TI", supplier, budget, new BigDecimal("450.00"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("INSUFFICIENT_BUDGET");
    }

    @Test
    void shouldApproveWhenTotalAmountEqualsAvailableBudget() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("400.00"));

        var decision =
                policyService.evaluateWithDoA(
                        "TI", supplier, budget, new BigDecimal("400.00"), BigDecimal.ZERO, 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.APPROVED);
        assertThat(decision.ruleTriggered()).isEqualTo("AUTO_APPROVAL_UP_TO_500");
    }

    @Test
    void shouldRejectDepartmentDifferentFromTI() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"));

        var decision =
                policyService.evaluate(
                        "Financeiro", supplier, budget, new BigDecimal("100.00"), 1, 3L);

        assertThat(decision.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(decision.ruleTriggered()).isEqualTo("DEPARTMENT_NOT_ALLOWED");
    }

    @Test
    void shouldRejectNullDepartmentAndNonPositiveTotalAmount() {
        Supplier supplier = new Supplier("TechCorp", SupplierStatus.ACTIVE);
        Budget budget = new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"));

        var nullDept =
                policyService.evaluateWithDoA(
                        null, supplier, budget, new BigDecimal("100.00"), BigDecimal.ZERO, 1, 3L);
        assertThat(nullDept.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(nullDept.ruleTriggered()).isEqualTo("DEPARTMENT_NOT_ALLOWED");

        var nullAmount =
                policyService.evaluateWithDoA("TI", supplier, budget, null, BigDecimal.ZERO, 1, 3L);
        assertThat(nullAmount.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(nullAmount.ruleTriggered()).isEqualTo("INVALID_ORDER_AMOUNT");

        var zeroAmount =
                policyService.evaluateWithDoA(
                        "TI", supplier, budget, BigDecimal.ZERO, BigDecimal.ZERO, 1, 3L);
        assertThat(zeroAmount.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(zeroAmount.ruleTriggered()).isEqualTo("INVALID_ORDER_AMOUNT");

        var negativeAmount =
                policyService.evaluateWithDoA(
                        "TI", supplier, budget, new BigDecimal("-10.00"), BigDecimal.ZERO, 1, 3L);
        assertThat(negativeAmount.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(negativeAmount.ruleTriggered()).isEqualTo("INVALID_ORDER_AMOUNT");
    }

    @Test
    void shouldReturnCleanMessageWhenNoQuotesAndMaxDeliveryDaysIsNull() {
        var result = policyService.selectOptimalQuote(java.util.List.of(), null, null);

        assertThat(result.selectedQuote()).isNull();
        assertThat(result.rejection()).isNotNull();
        assertThat(result.rejection().ruleTriggered()).isEqualTo("SLA_DELIVERY_EXCEEDED");
        assertThat(result.rejection().reason()).doesNotContain("null");
    }

    @Test
    void shouldPluralizeDeliveryDaysInPortuguese() {
        var oneDaySla = policyService.selectOptimalQuote(java.util.List.of(), 1, null);
        assertThat(oneDaySla.rejection().reason()).contains("1 dia").doesNotContain("1 dias");

        var threeDaysSla = policyService.selectOptimalQuote(java.util.List.of(), 3, null);
        assertThat(threeDaysSla.rejection().reason()).contains("3 dias");

        Supplier fastSupplier = new Supplier("Fast", SupplierStatus.ACTIVE);
        Supplier slowSupplier = new Supplier("Slow", SupplierStatus.ACTIVE);
        org.springframework.test.util.ReflectionTestUtils.setField(fastSupplier, "id", 1L);
        org.springframework.test.util.ReflectionTestUtils.setField(slowSupplier, "id", 2L);
        com.portfolio.procurement.model.Quote fastQuote =
                new com.portfolio.procurement.model.Quote(
                        fastSupplier, null, "Mouse", new BigDecimal("100.00"), 1);
        com.portfolio.procurement.model.Quote slowQuote =
                new com.portfolio.procurement.model.Quote(
                        slowSupplier, null, "Mouse", new BigDecimal("120.00"), 3);

        var suboptimal =
                policyService.selectOptimalQuote(java.util.List.of(fastQuote, slowQuote), null, 2L);
        assertThat(suboptimal.rejection().ruleTriggered()).isEqualTo("SUBOPTIMAL_QUOTE_SELECTED");
        assertThat(suboptimal.rejection().reason()).contains("1 dia)").doesNotContain("1 dias");

        var supplierExceedsOneDay =
                policyService.selectOptimalQuote(java.util.List.of(fastQuote, slowQuote), 1, 2L);
        assertThat(supplierExceedsOneDay.rejection().ruleTriggered())
                .isEqualTo("SLA_DELIVERY_EXCEEDED");
        assertThat(supplierExceedsOneDay.rejection().reason())
                .contains("1 dia")
                .doesNotContain("1 dias");
    }
}
