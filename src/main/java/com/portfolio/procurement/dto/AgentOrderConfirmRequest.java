package com.portfolio.procurement.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentOrderConfirmRequest(
        UUID conversationId,
        @NotBlank @Size(max = 200) String itemName,
        @NotNull @Positive @Max(10000) Integer quantity,
        Long supplierId,
        @Positive Integer maxDeliveryDays,
        @NotNull @Positive BigDecimal expectedUnitPrice,
        @NotNull @Positive BigDecimal expectedTotalAmount,
        @Size(max = 100) String beneficiaryTeam,
        @Size(max = 1000) String justification,
        ExpenseType expectedExpenseType,
        ApproverRole expectedApproverRole,
        OrderStatus expectedPredictedStatus,
        @Positive Integer expectedDeliveryDays) {

    public AgentOrderConfirmRequest(
            UUID conversationId,
            String itemName,
            Integer quantity,
            Long supplierId,
            Integer maxDeliveryDays,
            BigDecimal expectedUnitPrice,
            BigDecimal expectedTotalAmount,
            String beneficiaryTeam,
            String justification) {
        this(
                conversationId,
                itemName,
                quantity,
                supplierId,
                maxDeliveryDays,
                expectedUnitPrice,
                expectedTotalAmount,
                beneficiaryTeam,
                justification,
                null,
                null,
                null,
                null);
    }
}
