package com.portfolio.procurement.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;

public record CreateOrderRequest(
        @NotBlank String requester,
        @NotBlank String department,
        @NotBlank String itemName,
        @NotNull @Positive Integer quantity,
        @NotNull Long supplierId,
        @NotNull @Positive BigDecimal totalAmount,
        String agentJustification,
        Integer promptTokens,
        Integer completionTokens,
        BigDecimal estimatedCostUsd
) {
}
