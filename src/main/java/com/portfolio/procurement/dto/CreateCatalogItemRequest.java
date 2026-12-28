package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ItemCategory;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateCatalogItemRequest(
        @NotBlank @Size(max = 200) String itemName,
        @NotNull ItemCategory category,
        @NotBlank @Size(max = 100) String capabilityKey,
        @NotNull BillingCycle billingCycle,
        @NotNull DataClassification dataClassification,
        boolean sanctioned) {}
