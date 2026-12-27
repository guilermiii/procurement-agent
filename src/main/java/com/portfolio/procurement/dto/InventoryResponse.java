package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;

import java.time.OffsetDateTime;

public record InventoryResponse(
        Long id,
        Long catalogItemId,
        String capabilityKey,
        InventoryType inventoryType,
        Integer availableQuantity,
        String sourceReference,
        OffsetDateTime updatedAt
) {
    public static InventoryResponse from(InternalInventory inv) {
        return new InventoryResponse(
                inv.getId(),
                inv.getCatalogItemId(),
                inv.getCapabilityKey(),
                inv.getInventoryType(),
                inv.getAvailableQuantity(),
                inv.getSourceReference(),
                inv.getUpdatedAt());
    }
}
