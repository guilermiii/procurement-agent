package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.CatalogInclusionStatus;
import java.time.Instant;
import java.util.UUID;

public record CatalogInclusionRequestResponse(
        Long id,
        String itemName,
        String editionOrVersion,
        Integer estimatedQuantity,
        String justification,
        String beneficiaryTeam,
        String requesterSub,
        String department,
        UUID conversationId,
        CatalogInclusionStatus status,
        String triageNotes,
        String decidedBy,
        Instant decidedAt,
        Long createdCatalogItemId,
        Instant createdAt,
        Instant updatedAt) {}
