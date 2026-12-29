package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.CatalogInclusionStatus;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ItemCategory;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record TriageCatalogInclusionRequest(
        @NotNull CatalogInclusionStatus decision,
        @Size(max = 1000) String triageNotes,
        ItemCategory category,
        @Size(max = 100) String capabilityKey,
        BillingCycle billingCycle,
        DataClassification dataClassification,
        Boolean sanctioned) {}
