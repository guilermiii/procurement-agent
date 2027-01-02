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
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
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
    public static final BigDecimal COORDINATOR_APPROVAL_LIMIT = new BigDecimal("2000.00");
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

    @BusinessRule(
            id = "RN-08",
            title = "Calculo deterministico de TCV",
            phase = "QUOTE_INFOSEC",
            summary =
                    "MONTHLY = unitPrice * 12 * quantity; ONE_TIME/ANNUAL = unitPrice * quantity.",
            codes = {RuleCode.INVALID_ORDER_AMOUNT})
    public BigDecimal calculateTcv(BigDecimal unitPrice, BillingCycle billingCycle, int quantity) {
        BigDecimal qty = BigDecimal.valueOf(quantity);
        if (billingCycle == BillingCycle.MONTHLY) {
            return unitPrice.multiply(BigDecimal.valueOf(12)).multiply(qty);
        }
        return unitPrice.multiply(qty);
    }

    @BusinessRule(
            id = "RN-09",
            title = "Classificacao contabil CAPEX vs OPEX",
            phase = "QUOTE_INFOSEC",
            summary = "HARDWARE com unitPrice >= R$ 1.200,00 -> CAPEX; demais casos -> OPEX.")
    public ExpenseType classifyExpenseType(ItemCategory category, BigDecimal unitPrice) {
        if (category == ItemCategory.HARDWARE && unitPrice.compareTo(CAPEX_THRESHOLD) >= 0) {
            return ExpenseType.CAPEX;
        }
        return ExpenseType.OPEX;
    }

    @BusinessRule(
            id = "RN-05",
            title = "Conformidade InfoSec / SOC 2 / LGPD (UTC)",
            phase = "QUOTE_INFOSEC",
            summary =
                    "SAAS/CLOUD/SERVICE CONFIDENTIAL exige certificacao valida em UTC; RESTRICTED_PII exige tambem DPA assinado.",
            codes = {RuleCode.INFOSEC_COMPLIANCE_FAILED})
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

    @BusinessRule(
            id = "RN-07",
            title = "SLA e selecao otima de cotacao",
            phase = "QUOTE_INFOSEC",
            summary =
                    "Filtra por maxDeliveryDays e exige o par minimo (unitPrice ASC, deliveryDays ASC).",
            codes = {
                RuleCode.SLA_DELIVERY_EXCEEDED,
                RuleCode.QUOTE_NOT_FOUND_FOR_SUPPLIER,
                RuleCode.SUBOPTIMAL_QUOTE_SELECTED
            })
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
                            OrderStatus.REJECTED,
                            null,
                            RuleCode.SLA_DELIVERY_EXCEEDED.code(),
                            slaReason));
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
                            RuleCode.QUOTE_NOT_FOUND_FOR_SUPPLIER.code(),
                            "Cotacao nao encontrada ou inelegivel (InfoSec/LGPD) para o fornecedor informado"));
        }

        Quote requested = requestedOpt.get();
        if (maxDeliveryDays != null && requested.getDeliveryDays() > maxDeliveryDays) {
            return new QuoteSelectionResult(
                    null,
                    new PolicyDecision(
                            OrderStatus.REJECTED,
                            null,
                            RuleCode.SLA_DELIVERY_EXCEEDED.code(),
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
                            RuleCode.SUBOPTIMAL_QUOTE_SELECTED.code(),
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

    @BusinessRule(
            id = "RN-10",
            title = "Avaliacao de politica sem janela anti-split 24h",
            phase = "DOA_LOCKS",
            summary = "Delega para evaluateWithDoA com recentSpend24h = 0.",
            codes = {
                RuleCode.EXCEEDS_MAX_LIMIT,
                RuleCode.INSUFFICIENT_BUDGET,
                RuleCode.AUTO_APPROVAL_UP_TO_500
            })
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

    @BusinessRule(
            id = "RN-01",
            title = "Restricao de departamento TI",
            phase = "PRE_QUOTE",
            summary = "Somente departamento TI (case-insensitive) e permitido.",
            codes = {RuleCode.DEPARTMENT_NOT_ALLOWED})
    @BusinessRule(
            id = "RN-04",
            title = "Fornecedor ativo obrigatorio",
            phase = "QUOTE_INFOSEC",
            summary = "Fornecedores BLOCKED nao podem receber pedidos.",
            codes = {RuleCode.SUPPLIER_BLOCKED})
    @BusinessRule(
            id = "RN-06",
            title = "Minimo de 3 cotacoes ACTIVE",
            phase = "QUOTE_INFOSEC",
            summary = "Exige pelo menos 3 cotacoes de fornecedores ACTIVE independente do valor.",
            codes = {RuleCode.MINIMUM_THREE_QUOTES_REQUIRED})
    @BusinessRule(
            id = "RN-10",
            title = "Teto maximo, saldo disponivel e auto-aprovacao",
            phase = "DOA_LOCKS",
            summary =
                    "Rejeita > R$ 25.000,00 ou > saldo disponivel; auto-aprova <= R$ 500,00 com qtd = 1.",
            codes = {
                RuleCode.INVALID_ORDER_AMOUNT,
                RuleCode.EXCEEDS_MAX_LIMIT,
                RuleCode.INSUFFICIENT_BUDGET,
                RuleCode.AUTO_APPROVAL_UP_TO_500
            })
    @BusinessRule(
            id = "RN-11",
            title = "Alcada multinivel DoA",
            phase = "DOA_LOCKS",
            summary =
                    "R$ 500,01..2.000,00 ou qtd > 1 -> IT_COORDINATOR; R$ 2.000,01..5.000,00 -> IT_MANAGER; R$ 5.000,01..25.000,00 -> IT_DIRECTOR.",
            codes = {
                RuleCode.COORDINATOR_APPROVAL_UP_TO_2000,
                RuleCode.MANAGER_APPROVAL_UP_TO_5000,
                RuleCode.DIRECTOR_APPROVAL_UP_TO_25000,
                RuleCode.MULTIPLE_UNITS_REQUIRE_APPROVAL
            })
    @BusinessRule(
            id = "RN-12",
            title = "Janela anti-split PO de 24 horas",
            phase = "DOA_LOCKS",
            summary =
                    "Soma pedidos APPROVED/PENDING_APPROVAL das ultimas 24h do solicitante para aplicar teto e alcada.",
            codes = {
                RuleCode.ANTI_SPLIT_24H_THRESHOLD_EXCEEDED,
                RuleCode.ANTI_SPLIT_24H_MANAGER_THRESHOLD_EXCEEDED,
                RuleCode.ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED,
                RuleCode.ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED
            })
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
                    RuleCode.DEPARTMENT_NOT_ALLOWED.code(),
                    "Apenas o departamento TI e permitido");
        }

        if (totalAmount == null || totalAmount.compareTo(BigDecimal.ZERO) <= 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    RuleCode.INVALID_ORDER_AMOUNT.code(),
                    "Valor total do pedido deve ser maior que zero");
        }

        if (supplier.getStatus() != SupplierStatus.ACTIVE) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    RuleCode.SUPPLIER_BLOCKED.code(),
                    "Fornecedor bloqueado nao pode receber pedidos");
        }

        if (activeQuotesCount < MINIMUM_ACTIVE_QUOTES) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    RuleCode.MINIMUM_THREE_QUOTES_REQUIRED.code(),
                    "Minimo de 3 cotacoes de fornecedores ACTIVE obrigatorio");
        }

        BigDecimal safeRecent = recentSpend24h != null ? recentSpend24h : BigDecimal.ZERO;
        BigDecimal cumulative24h = safeRecent.add(totalAmount);

        if (totalAmount.compareTo(DIRECTOR_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    RuleCode.EXCEEDS_MAX_LIMIT.code(),
                    "Valor acima do limite maximo permitido (R$ 25.000,00)");
        }

        if (cumulative24h.compareTo(DIRECTOR_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    RuleCode.ANTI_SPLIT_24H_MAX_LIMIT_EXCEEDED.code(),
                    "Acumulado de 24h (R$ "
                            + cumulative24h
                            + ") excede o limite maximo de R$ 25.000,00");
        }

        if (totalAmount.compareTo(budget.getAvailableBudget()) > 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    null,
                    RuleCode.INSUFFICIENT_BUDGET.code(),
                    "Orçamento insuficiente");
        }

        if (totalAmount.compareTo(MANAGER_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_DIRECTOR,
                    RuleCode.DIRECTOR_APPROVAL_UP_TO_25000.code(),
                    null);
        }

        if (cumulative24h.compareTo(MANAGER_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_DIRECTOR,
                    RuleCode.ANTI_SPLIT_24H_DIRECTOR_THRESHOLD_EXCEEDED.code(),
                    null);
        }

        if (totalAmount.compareTo(COORDINATOR_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_MANAGER,
                    RuleCode.MANAGER_APPROVAL_UP_TO_5000.code(),
                    null);
        }

        if (cumulative24h.compareTo(COORDINATOR_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_MANAGER,
                    RuleCode.ANTI_SPLIT_24H_MANAGER_THRESHOLD_EXCEEDED.code(),
                    null);
        }

        if (totalAmount.compareTo(AUTO_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_COORDINATOR,
                    RuleCode.COORDINATOR_APPROVAL_UP_TO_2000.code(),
                    null);
        }

        if (quantity > 1) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_COORDINATOR,
                    RuleCode.MULTIPLE_UNITS_REQUIRE_APPROVAL.code(),
                    null);
        }

        if (cumulative24h.compareTo(AUTO_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.PENDING_APPROVAL,
                    ApproverRole.IT_COORDINATOR,
                    RuleCode.ANTI_SPLIT_24H_THRESHOLD_EXCEEDED.code(),
                    null);
        }

        return new PolicyDecision(
                OrderStatus.APPROVED, null, RuleCode.AUTO_APPROVAL_UP_TO_500.code(), null);
    }
}
