package com.portfolio.procurement.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;

public record CreateOrderRequest(
        @NotBlank String requester,
        @NotBlank String department,
        @NotBlank String itemName,
        @NotNull @Positive Integer quantity,
        @NotNull Long supplierId,
        @NotNull @Positive BigDecimal totalAmount,
        String agentJustification,
        @PositiveOrZero Integer promptTokens,
        @PositiveOrZero Integer completionTokens,
        @PositiveOrZero BigDecimal estimatedCostUsd
) {
}
