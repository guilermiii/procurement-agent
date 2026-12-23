package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.OrderStatus;

import java.math.BigDecimal;

public record AgentOrderResponse(
        String idempotencyKey,
        OrderStatus status,
        String justification,
        int promptTokens,
        int completionTokens,
        BigDecimal estimatedCostUsd
) {
}
