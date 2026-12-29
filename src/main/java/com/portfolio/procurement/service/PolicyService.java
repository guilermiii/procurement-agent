package com.portfolio.procurement.service;

import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;

@Service
public class PolicyService {

    public static final String ALLOWED_DEPARTMENT = "TI";
    public static final BigDecimal AUTO_APPROVAL_LIMIT = new BigDecimal("500.00");
    public static final BigDecimal MANAGER_APPROVAL_LIMIT = new BigDecimal("5000.00");
    public static final BigDecimal DIRECTOR_APPROVAL_LIMIT = new BigDecimal("25000.00");
    public static final BigDecimal CAPEX_THRESHOLD = new BigDecimal("1200.00");
    public static final long MINIMUM_ACTIVE_QUOTES = 3L;

    public record PolicyDecision(
            OrderStatus status,
            ApproverRole requiredApproverRole,
            String ruleTriggered,
            String reason) {}

    public record QuoteSelectionResult(Quote selectedQuote, PolicyDecision rejection) {}

    public BigDecimal calculateTcv(BigDecimal unitPrice, BillingCycle billingCycle, int quantity) {
        BigDecimal qty = BigDecimal.valueOf(quantity);
        if (billingCycle == BillingCycle.MONTHLY) {
            return unitPrice.multiply(BigDecimal.valueOf(12)).multiply(qty);
        }
        return unitPrice.multiply(qty);
    }

    public ExpenseType classifyExpenseType(ItemCategory category, BigDecimal unitPrice) {
        if (category == ItemCategory.HARDWARE && unitPrice.compareTo(CAPEX_THRESHOLD) >= 0) {
            return ExpenseType.CAPEX;
        }
        return ExpenseType.OPEX;
    }

    public boolean isInfosecCompliant(
            Supplier supplier,
            ItemCategory category,
            DataClassification dataClassification,
            LocalDate todayUtc) {
        boolean requiresGate =
                category == ItemCategory.SAAS
                        || category == ItemCategory.CLOUD
                        || category == ItemCategory.SERVICE;
        if (!requiresGate) {
            return true;
        }
        if (dataClassification == DataClassification.PUBLIC
                || dataClassification == DataClassification.INTERNAL) {
            return true;
        }
        boolean validCert =
                supplier.isInfosecCertified()
                        && supplier.getInfosecExpiresAt() != null
                        && !supplier.getInfosecExpiresAt().isBefore(todayUtc);
        if (dataClassification == DataClassification.CONFIDENTIAL) {
            return validCert;
        }
        // RESTRICTED_PII exige tambem DPA assinado
        return validCert && supplier.isDpaSigned();
    }

    public QuoteSelectionResult selectOptimalQuote(
            List<Quote> eligibleQuotes, Integer maxDeliveryDays, Long requestedSupplierId) {
        List<Quote> slaFiltered =
                eligibleQuotes.stream()
                        .filter(q -> q.getSupplier().getStatus() == SupplierStatus.ACTIVE)
                        .filter(
                                q ->
                                        maxDeliveryDays == null
                                                || q.getDeliveryDays() <= maxDeliveryDays)
                        .sorted(
                                Comparator.comparing(Quote::getUnitPrice)
                                        .thenComparing(Quote::getDeliveryDays)
                                        .thenComparing(q -> q.getSupplier().getId()))
                        .toList();

        if (slaFiltered.isEmpty()) {
            String slaReason =
                    maxDeliveryDays != null
                            ? "Nenhuma cotacao elegivel atende ao prazo maximo de entrega de "
                                    + diasLabel(maxDeliveryDays)
                            : "Nenhuma cotacao elegivel encontrada para o item solicitado";
            return new QuoteSelectionResult(
                    null,
                    new PolicyDecision(
                            OrderStatus.REJECTED, null, "SLA_DELIVERY_EXCEEDED", slaReason));
        }

        Quote best = slaFiltered.getFirst();

        if (requestedSupplierId == null) {
            return new QuoteSelectionResult(best, null);
        }

        Optional<Quote> requestedOpt =
                eligibleQuotes.stream()
                        .filter(q -> q.getSupplier().getId().equals(requestedSupplierId))
                        .findFirst();

        if (requestedOpt.isEmpty()) {
            return new QuoteSelectionResult(
                    null,
                    new PolicyDecision(
                            OrderStatus.REJECTED,
                            null,
                            "QUOTE_NOT_FOUND_FOR_SUPPLIER",
                            "Cotacao nao encontrada ou inelegivel (InfoSec/LGPD) para o fornecedor informado"));
        }

        Quote requested = requestedOpt.get();
        if (maxDeliveryDays != null && requested.getDeliveryDays() > maxDeliveryDays) {
            return new QuoteSelectionResult(
                    null,
                    new PolicyDecision(
                            OrderStatus.REJECTED,
                            null,
                            "SLA_DELIVERY_EXCEEDED",
                            "Cotacao do fornecedor informado excede o prazo maximo de "
                                    + diasLabel(maxDeliveryDays)));
        }

        boolean samePrice = requested.getUnitPrice().compareTo(best.getUnitPrice()) == 0;
        boolean sameDelivery = requested.getDeliveryDays().equals(best.getDeliveryDays());
        if (!samePrice || !sameDelivery) {
            return new QuoteSelectionResult(
                    null,
                    new PolicyDecision(
                            OrderStatus.REJECTED,
                            null,
                            "SUBOPTIMAL_QUOTE_SELECTED",
                            "Existe cotacao elegivel mais vantajosa ("
                                    + best.getSupplier().getName()
                                    + ", R$ "
                                    + best.getUnitPrice()
                                    + ", "
                                    + diasLabel(best.getDeliveryDays())
                                    + ")"));
        }

        return new QuoteSelectionResult(requested, null);
    }

    private static String diasLabel(int days) {
        return days == 1 ? "1 dia" : days + " dias";
    }

    public PolicyDecision evaluate(
            String department,
            Supplier supplier,
            Budget budget,
            BigDecimal totalAmount,
            int quantity,
            long activeQuotesCount) {
        return evaluateWithDoA(
                department,
                supplier,
                budget,
                totalAmount,
                BigDecimal.ZERO,
                quantity,
                activeQuotesCount);
    }

    public PolicyDecision evaluateWithDoA(
            String department,
            Supplier supplier,
            Budget budget,
            BigDecimal totalAmount,
            BigDecimal recentSpend24h,
            int quantity,
            long activeQuotesCount) {
        if (department == null || !ALLOWED_DEPARTMENT.equalsIgnoreCase(department.trim())) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    "DEPARTMENT_NOT_ALLOWED",
                    "Apenas o departamento TI e permitido");
        }

        if (totalAmount == null || totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    "INVALID_ORDER_AMOUNT",
                    "Valor total do pedido deve ser maior que zero");
        }

        if (supplier.getStatus() != SupplierStatus.ACTIVE) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    "SUPPLIER_BLOCKED",
                    "Fornecedor bloqueado nao pode receber pedidos");
        }

        if (activeQuotesCount < MINIMUM_ACTIVE_QUOTES) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    "MINIMUM_THREE_QUOTES_REQUIRED",
                    "Minimo de 3 cotacoes de fornecedores ACTIVE obrigatorio");
        }

        BigDecimal safeRecent = recentSpend24h != null ? recentSpend24h : BigDecimal.ZERO;
        BigDecimal cumulative24h = safeRecent.add(totalAmount);

        if (totalAmount.compareTo(DIRECTOR_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    "EXCEEDS_MAX_LIMIT",
                    "Valor acima do limite maximo permitido (R$ 25.000,00)");
        }

        if (cumulative24h.compareTo(DIRECTOR_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    "ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED",
                    "Acumulado de 24h (R$ "
                            + cumulative24h
                            + ") excede o limite maximo de R$ 25.000,00");
        }

        if (totalAmount.compareTo(budget.getAvailableBudget()) > 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED, null, "INSUFFICIENT_BUDGET", "Orçamento insuficiente");
        }

        if (totalAmount.compareTo(MANAGER_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_DIRECTOR,
                    "DIRECTOR_APPROVAL_UP_TO_25000",
                    null);
        }

        if (cumulative24h.compareTo(MANAGER_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_DIRECTOR,
                    "ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED",
                    null);
        }

        if (totalAmount.compareTo(AUTO_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_MANAGER,
                    "MANAGER_APPROVAL_UP_TO_5000",
                    null);
        }

        if (quantity > 1) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_MANAGER,
                    "MULTIPLE_UNITS_REQUIRE_APPROVAL",
                    null);
        }

        if (cumulative24h.compareTo(AUTO_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_MANAGER,
                    "ANTI_SPLIT_24H_THRESHOLD_EXCEEDED",
                    null);
        }

        return new PolicyDecision(OrderStatus.APPROVED, null, "AUTO_APPROVAL_UP_TO_500", null);
    }
}
