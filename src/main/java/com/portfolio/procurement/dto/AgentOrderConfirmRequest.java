package com.portfolio.procurement.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentOrderConfirmRequest(
        UUID conversationId,
        @NotBlank String itemName,
        @NotNull @Positive Integer quantity,
        Long supplierId,
        Integer maxDeliveryDays,
        @NotNull @Positive BigDecimal expectedUnitPrice,
        @NotNull @Positive BigDecimal expectedTotalAmount,
        String beneficiaryTeam,
        String justification) {}
