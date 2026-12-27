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
@Table(name = "catalog_items")
public class CatalogItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "item_name", nullable = false, length = 200)
    private String itemName;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private ItemCategory category;

    @Column(name = "capability_key", nullable = false, length = 100)
    private String capabilityKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "billing_cycle", nullable = false, length = 20)
    private BillingCycle billingCycle;

    @Enumerated(EnumType.STRING)
    @Column(name = "data_classification", nullable = false, length = 30)
    private DataClassification dataClassification;

    @Column(nullable = false)
    private boolean sanctioned = true;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC);

    protected CatalogItem() {
    }

    public CatalogItem(
            String itemName,
            ItemCategory category,
            String capabilityKey,
            BillingCycle billingCycle,
            DataClassification dataClassification,
            boolean sanctioned) {
        this.itemName = itemName;
        this.category = category;
        this.capabilityKey = capabilityKey;
        this.billingCycle = billingCycle;
        this.dataClassification = dataClassification;
        this.sanctioned = sanctioned;
        this.createdAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public Long getId() {
        return id;
    }

    public String getItemName() {
        return itemName;
    }

    public ItemCategory getCategory() {
        return category;
    }

    public String getCapabilityKey() {
        return capabilityKey;
    }

    public BillingCycle getBillingCycle() {
        return billingCycle;
    }

    public DataClassification getDataClassification() {
        return dataClassification;
    }

    public boolean isSanctioned() {
        return sanctioned;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
