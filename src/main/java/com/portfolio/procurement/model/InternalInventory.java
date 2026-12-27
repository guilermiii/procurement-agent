package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Entity
@Table(name = "internal_inventory")
public class InternalInventory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "catalog_item_id", nullable = false)
    private Long catalogItemId;

    @Column(name = "capability_key", nullable = false, length = 100)
    private String capabilityKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "inventory_type", nullable = false, length = 30)
    private InventoryType inventoryType;

    @Column(name = "available_quantity", nullable = false)
    private Integer availableQuantity;

    @Column(name = "source_reference", nullable = false, length = 120)
    private String sourceReference;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now(ZoneOffset.UTC);

    protected InternalInventory() {
    }

    public InternalInventory(
            Long catalogItemId,
            String capabilityKey,
            InventoryType inventoryType,
            Integer availableQuantity,
            String sourceReference) {
        this.catalogItemId = catalogItemId;
        this.capabilityKey = capabilityKey;
        this.inventoryType = inventoryType;
        this.availableQuantity = availableQuantity;
        this.sourceReference = sourceReference;
        this.updatedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public Long getId() {
        return id;
    }

    public Long getCatalogItemId() {
        return catalogItemId;
    }

    public String getCapabilityKey() {
        return capabilityKey;
    }

    public InventoryType getInventoryType() {
        return inventoryType;
    }

    public Integer getAvailableQuantity() {
        return availableQuantity;
    }

    public String getSourceReference() {
        return sourceReference;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}
