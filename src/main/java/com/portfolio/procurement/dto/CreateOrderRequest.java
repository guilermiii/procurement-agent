package com.portfolio.procurement.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

public record CreateOrderRequest(
        String requester,
        String department,
        @NotBlank @Size(max = 200) String itemName,
        @NotNull @Positive @Max(10000) Integer quantity,
        Long supplierId,
        @Positive Integer maxDeliveryDays,
        @Size(max = 1000) String agentJustification,
        @PositiveOrZero Integer promptTokens,
        @PositiveOrZero Integer completionTokens,
        @PositiveOrZero BigDecimal estimatedCostUsd,
        @Size(max = 100) String beneficiaryTeam) {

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
