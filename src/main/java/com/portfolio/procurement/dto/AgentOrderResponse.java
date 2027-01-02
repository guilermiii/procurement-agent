package com.portfolio.procurement.dto;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.security.OperationalRedactionSupport;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentOrderResponse(
        String idempotencyKey,
        UUID conversationId,
        AgentResponseMode responseMode,
        Long purchaseOrderId,
        OrderStatus status,
        ExpenseType expenseType,
        BigDecimal totalAmount,
        ApproverRole requiredApproverRole,
        String ruleTriggered,
        String beneficiaryTeam,
        String justification,
        List<QuickReplyOption> quickReplies,
        List<CatalogLookupResponse> catalogOptions,
        List<ProcurementTools.OrderSummary> orderSummaries,
        List<ProcurementTools.BudgetSummary> budgetSummaries,
        OrderConfirmationPreview confirmationPreview,
        int promptTokens,
        int completionTokens,
        BigDecimal estimatedCostUsd) {

    @JsonCreator
    public AgentOrderResponse(
            @JsonProperty("idempotencyKey") String idempotencyKey,
            @JsonProperty("conversationId") UUID conversationId,
            @JsonProperty("responseMode") AgentResponseMode responseMode,
            @JsonProperty("purchaseOrderId") Long purchaseOrderId,
            @JsonProperty("status") OrderStatus status,
            @JsonProperty("expenseType") ExpenseType expenseType,
            @JsonProperty("totalAmount") BigDecimal totalAmount,
            @JsonProperty("requiredApproverRole") ApproverRole requiredApproverRole,
            @JsonProperty("ruleTriggered") String ruleTriggered,
            @JsonProperty("beneficiaryTeam") String beneficiaryTeam,
            @JsonProperty("justification") String justification,
            @JsonProperty("quickReplies") List<QuickReplyOption> quickReplies,
            @JsonProperty("catalogOptions") List<CatalogLookupResponse> catalogOptions,
            @JsonProperty("orderSummaries") List<ProcurementTools.OrderSummary> orderSummaries,
            @JsonProperty("budgetSummaries") List<ProcurementTools.BudgetSummary> budgetSummaries,
            @JsonProperty("confirmationPreview") OrderConfirmationPreview confirmationPreview,
            @JsonProperty("promptTokens") int promptTokens,
            @JsonProperty("completionTokens") int completionTokens,
            @JsonProperty("estimatedCostUsd") BigDecimal estimatedCostUsd) {
        this.idempotencyKey = idempotencyKey;
        this.conversationId = conversationId;
        this.responseMode =
                responseMode != null
                        ? responseMode
                        : inferResponseMode(purchaseOrderId, status, ruleTriggered);
        this.purchaseOrderId = purchaseOrderId;
        this.status = status;
        this.expenseType = expenseType;
        this.totalAmount = totalAmount;
        this.requiredApproverRole = requiredApproverRole;
        this.ruleTriggered = ruleTriggered;
        this.beneficiaryTeam = beneficiaryTeam;
        this.justification = justification;
        this.quickReplies = QuickReplyOption.sanitizeList(quickReplies);
        this.catalogOptions = catalogOptions != null ? List.copyOf(catalogOptions) : List.of();
        this.orderSummaries = orderSummaries != null ? List.copyOf(orderSummaries) : List.of();
        this.budgetSummaries = budgetSummaries != null ? List.copyOf(budgetSummaries) : List.of();
        this.confirmationPreview = confirmationPreview;
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.estimatedCostUsd = estimatedCostUsd;
    }

    public AgentOrderResponse(
            String idempotencyKey,
            UUID conversationId,
            AgentResponseMode responseMode,
            Long purchaseOrderId,
            OrderStatus status,
            ExpenseType expenseType,
            BigDecimal totalAmount,
            ApproverRole requiredApproverRole,
            String ruleTriggered,
            String beneficiaryTeam,
            String justification,
            List<QuickReplyOption> quickReplies,
            List<CatalogLookupResponse> catalogOptions,
            List<ProcurementTools.OrderSummary> orderSummaries,
            List<ProcurementTools.BudgetSummary> budgetSummaries,
            int promptTokens,
            int completionTokens,
            BigDecimal estimatedCostUsd) {
        this(
                idempotencyKey,
                conversationId,
                responseMode,
                purchaseOrderId,
                status,
                expenseType,
                totalAmount,
                requiredApproverRole,
                ruleTriggered,
                beneficiaryTeam,
                justification,
                quickReplies,
                catalogOptions,
                orderSummaries,
                budgetSummaries,
                null,
                promptTokens,
                completionTokens,
                estimatedCostUsd);
    }

    public AgentOrderResponse(
            String idempotencyKey,
            AgentResponseMode responseMode,
            Long purchaseOrderId,
            OrderStatus status,
            ExpenseType expenseType,
            BigDecimal totalAmount,
            ApproverRole requiredApproverRole,
            String ruleTriggered,
            String beneficiaryTeam,
            String justification,
            List<QuickReplyOption> quickReplies,
            List<CatalogLookupResponse> catalogOptions,
            List<ProcurementTools.OrderSummary> orderSummaries,
            List<ProcurementTools.BudgetSummary> budgetSummaries,
            int promptTokens,
            int completionTokens,
            BigDecimal estimatedCostUsd) {
        this(
                idempotencyKey,
                null,
                responseMode,
                purchaseOrderId,
                status,
                expenseType,
                totalAmount,
                requiredApproverRole,
                ruleTriggered,
                beneficiaryTeam,
                justification,
                quickReplies,
                catalogOptions,
                orderSummaries,
                budgetSummaries,
                promptTokens,
                completionTokens,
                estimatedCostUsd);
    }

    public AgentOrderResponse(
            String idempotencyKey,
            AgentResponseMode responseMode,
            Long purchaseOrderId,
            OrderStatus status,
            ExpenseType expenseType,
            BigDecimal totalAmount,
            ApproverRole requiredApproverRole,
            String ruleTriggered,
            String justification,
            List<QuickReplyOption> quickReplies,
            List<CatalogLookupResponse> catalogOptions,
            List<ProcurementTools.OrderSummary> orderSummaries,
            List<ProcurementTools.BudgetSummary> budgetSummaries,
            int promptTokens,
            int completionTokens,
            BigDecimal estimatedCostUsd) {
        this(
                idempotencyKey,
                null,
                responseMode,
                purchaseOrderId,
                status,
                expenseType,
                totalAmount,
                requiredApproverRole,
                ruleTriggered,
                null,
                justification,
                quickReplies,
                catalogOptions,
                orderSummaries,
                budgetSummaries,
                promptTokens,
                completionTokens,
                estimatedCostUsd);
    }

    public AgentOrderResponse(
            String idempotencyKey,
            Long purchaseOrderId,
            OrderStatus status,
            ExpenseType expenseType,
            BigDecimal totalAmount,
            ApproverRole requiredApproverRole,
            String ruleTriggered,
            String justification,
            int promptTokens,
            int completionTokens,
            BigDecimal estimatedCostUsd) {
        this(
                idempotencyKey,
                null,
                inferResponseMode(purchaseOrderId, status, ruleTriggered),
                purchaseOrderId,
                status,
                expenseType,
                totalAmount,
                requiredApproverRole,
                ruleTriggered,
                null,
                justification,
                List.of(),
                List.of(),
                List.of(),
                List.of(),
                promptTokens,
                completionTokens,
                estimatedCostUsd);
    }

    public AgentOrderResponse withConversationId(UUID newConversationId) {
        return new AgentOrderResponse(
                idempotencyKey,
                newConversationId,
                responseMode,
                purchaseOrderId,
                status,
                expenseType,
                totalAmount,
                requiredApproverRole,
                ruleTriggered,
                beneficiaryTeam,
                justification,
                quickReplies,
                catalogOptions,
                orderSummaries,
                budgetSummaries,
                confirmationPreview,
                promptTokens,
                completionTokens,
                estimatedCostUsd);
    }

    public AgentOrderResponse redactForOperational() {
        List<CatalogLookupResponse> redactedCatalog =
                catalogOptions.stream().map(CatalogLookupResponse::redactForOperational).toList();
        String redactedJustification =
                OperationalRedactionSupport.redactRejectionReason(ruleTriggered, justification);
        List<QuickReplyOption> redactedQuickReplies =
                quickReplies.stream()
                        .filter(
                                qr ->
                                        !OperationalRedactionSupport.isBudgetQuickReply(
                                                qr.label(), qr.message()))
                        .toList();
        return new AgentOrderResponse(
                idempotencyKey,
                conversationId,
                responseMode,
                purchaseOrderId,
                status,
                expenseType,
                totalAmount,
                requiredApproverRole,
                ruleTriggered,
                beneficiaryTeam,
                redactedJustification,
                redactedQuickReplies,
                redactedCatalog,
                orderSummaries,
                List.of(),
                confirmationPreview,
                promptTokens,
                completionTokens,
                estimatedCostUsd);
    }

    private static AgentResponseMode inferResponseMode(
            Long purchaseOrderId, OrderStatus status, String ruleTriggered) {
        if (purchaseOrderId != null) {
            return AgentResponseMode.TRANSACTION;
        }
        if (status == null && "READ_ONLY_QUERY".equals(ruleTriggered)) {
            return AgentResponseMode.QUERY;
        }
        if (status == OrderStatus.REJECTED) {
            return AgentResponseMode.TRANSACTION;
        }
        return AgentResponseMode.CLARIFICATION;
    }
}
