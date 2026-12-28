package com.portfolio.procurement.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;

public record CreateOrderRequest(
        String requester,
        String department,
        @NotBlank String itemName,
        @NotNull @Positive @Max(10000) Integer quantity,
        Long supplierId,
        @Positive Integer maxDeliveryDays,
        String agentJustification,
        @PositiveOrZero Integer promptTokens,
        @PositiveOrZero Integer completionTokens,
        @PositiveOrZero BigDecimal estimatedCostUsd,
        String beneficiaryTeam) {

    public CreateOrderRequest(
            String requester,
            String department,
            String itemName,
            Integer quantity,
            Long supplierId,
            Integer maxDeliveryDays,
            String agentJustification,
            Integer promptTokens,
            Integer completionTokens,
            BigDecimal estimatedCostUsd) {
        this(
                requester,
                department,
                itemName,
                quantity,
                supplierId,
                maxDeliveryDays,
                agentJustification,
                promptTokens,
                completionTokens,
                estimatedCostUsd,
                null);
    }
}
