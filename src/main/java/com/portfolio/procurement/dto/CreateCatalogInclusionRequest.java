package com.portfolio.procurement.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record CreateCatalogInclusionRequest(
        @NotBlank @Size(max = 200) String itemName,
        @Size(max = 120) String editionOrVersion,
        @NotNull @Positive Integer estimatedQuantity,
        @NotBlank @Size(max = 1000) String justification,
        @Size(max = 100) String beneficiaryTeam,
        UUID conversationId) {}
