package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;

import java.math.BigDecimal;

public record AgentOrderResponse(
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
        BigDecimal estimatedCostUsd
) {
}
