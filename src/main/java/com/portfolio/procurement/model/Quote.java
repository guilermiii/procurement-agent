package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

@Entity
@Table(name = "quotes")
public class Quote {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "supplier_id", nullable = false)
    private Supplier supplier;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "catalog_item_id", nullable = false)
    private CatalogItem catalogItem;

    @Column(name = "item_name", nullable = false, length = 200)
    private String itemName;

    @Column(name = "unit_price", nullable = false, precision = 14, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "delivery_days", nullable = false)
    private Integer deliveryDays;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    protected Quote() {}

    public Quote(
            Supplier supplier,
            CatalogItem catalogItem,
            String itemName,
            BigDecimal unitPrice,
            Integer deliveryDays) {
        this.supplier = supplier;
        this.catalogItem = catalogItem;
        this.itemName = itemName;
        this.unitPrice = unitPrice;
        this.deliveryDays = deliveryDays;
        this.createdAt = OffsetDateTime.now();
    }

    public Long getId() {
        return id;
    }

    public Supplier getSupplier() {
        return supplier;
    }

    public CatalogItem getCatalogItem() {
        return catalogItem;
    }

    public String getItemName() {
        return itemName;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public Integer getDeliveryDays() {
        return deliveryDays;
    }

    public void updatePricing(BigDecimal unitPrice, Integer deliveryDays) {
        this.unitPrice = unitPrice;
        this.deliveryDays = deliveryDays;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
