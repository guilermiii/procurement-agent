package com.portfolio.procurement.agent.tools;

import com.portfolio.procurement.agent.AgentStepListener;
import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.OrderConfirmationPreview;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class TurnContextCollector {

    public static final int MAX_CATALOG_OPTIONS = 5;
    public static final int MAX_ORDER_SUMMARIES = 10;
    public static final int MAX_BUDGET_SUMMARIES = 4;

    private final Map<String, CatalogLookupResponse> catalogOptionsByItemName =
            new LinkedHashMap<>();
    private final Map<Long, ProcurementTools.OrderSummary> orderSummariesById =
            new LinkedHashMap<>();
    private final Map<String, ProcurementTools.BudgetSummary> budgetSummariesByKey =
            new LinkedHashMap<>();
    private final AgentStepListener stepListener;
    private boolean uncatalogedItemNotFound;
    private OrderConfirmationPreview confirmationPreview;
    private Boolean poCreated;
    private ProcurementTools.PolicyRejectionSignal policyRejection;

    public TurnContextCollector() {
        this(AgentStepListener.NOOP);
    }

    public TurnContextCollector(AgentStepListener stepListener) {
        this.stepListener = stepListener != null ? stepListener : AgentStepListener.NOOP;
    }

    public void emitStep(String step, String label, String status) {
        stepListener.onStep(step, label, status);
    }

    public synchronized void setConfirmationPreview(OrderConfirmationPreview preview) {
        this.confirmationPreview = preview;
    }

    public synchronized OrderConfirmationPreview confirmationPreview() {
        return confirmationPreview;
    }

    public synchronized void recordOrderSubmissionCreated(boolean created) {
        this.poCreated = created;
    }

    public synchronized Boolean poCreated() {
        return poCreated;
    }

    public synchronized void recordPolicyRejection(String ruleCode, String reason) {
        if (this.policyRejection != null || ruleCode == null || reason == null) {
            return;
        }
        String normalizedCode = ruleCode.trim().toUpperCase(Locale.ROOT);
        String sanitizedReason = reason.replace('\r', ' ').replace('\n', ' ').trim();
        if (!ProcurementTools.ALLOWED_POLICY_REJECTION_RULES.contains(normalizedCode)
                || sanitizedReason.isEmpty()) {
            return;
        }
        this.policyRejection =
                new ProcurementTools.PolicyRejectionSignal(normalizedCode, sanitizedReason);
    }

    public synchronized ProcurementTools.PolicyRejectionSignal policyRejection() {
        return policyRejection;
    }

    public synchronized void markUncatalogedItemNotFound() {
        this.uncatalogedItemNotFound = true;
    }

    public synchronized void markCatalogSearchMatched() {
        this.uncatalogedItemNotFound = false;
    }

    public synchronized boolean isUncatalogedItemNotFound() {
        return uncatalogedItemNotFound;
    }

    public synchronized void addCatalogOption(CatalogLookupResponse option) {
        if (option == null || option.itemName() == null) {
            return;
        }
        if (catalogOptionsByItemName.size() >= MAX_CATALOG_OPTIONS) {
            return;
        }
        String key = option.itemName().trim().toLowerCase(Locale.ROOT);
        catalogOptionsByItemName.putIfAbsent(key, option);
    }

    public synchronized void addOrderSummary(ProcurementTools.OrderSummary summary) {
        if (summary == null || summary.id() == null) {
            return;
        }
        if (orderSummariesById.size() >= MAX_ORDER_SUMMARIES) {
            return;
        }
        orderSummariesById.putIfAbsent(summary.id(), summary);
    }

    public synchronized void addBudgetSummary(ProcurementTools.BudgetSummary summary) {
        if (summary == null || summary.department() == null || summary.expenseType() == null) {
            return;
        }
        if (budgetSummariesByKey.size() >= MAX_BUDGET_SUMMARIES) {
            return;
        }
        String key =
                summary.department().trim().toUpperCase(Locale.ROOT)
                        + ":"
                        + summary.expenseType().trim().toUpperCase(Locale.ROOT);
        budgetSummariesByKey.putIfAbsent(key, summary);
    }

    public synchronized List<CatalogLookupResponse> catalogOptions() {
        return List.copyOf(catalogOptionsByItemName.values());
    }

    public synchronized List<ProcurementTools.OrderSummary> orderSummaries() {
        return List.copyOf(orderSummariesById.values());
    }

    public synchronized List<ProcurementTools.BudgetSummary> budgetSummaries() {
        return List.copyOf(budgetSummariesByKey.values());
    }
}
