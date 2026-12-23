package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

@Entity
@Table(name = "purchase_orders")
public class PurchaseOrder {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "idempotency_key", nullable = false, unique = true, length = 100)
    private String idempotencyKey;

    @Column(nullable = false, length = 120)
    private String requester;

    @Column(nullable = false, length = 50)
    private String department;

    @Column(name = "item_name", nullable = false, length = 200)
    private String itemName;

    @Column(nullable = false)
    private Integer quantity;

    @Column(name = "supplier_id")
    private Long supplierId;

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private OrderStatus status;

    @Column(name = "rejection_reason", length = 255)
    private String rejectionReason;

    @Column(name = "budget_debited", nullable = false)
    private boolean budgetDebited;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();

    protected PurchaseOrder() {
    }

    public PurchaseOrder(
            String idempotencyKey,
            String requester,
            String department,
            String itemName,
            Integer quantity,
            Long supplierId,
            BigDecimal totalAmount,
            OrderStatus status,
            String rejectionReason) {
        this.idempotencyKey = idempotencyKey;
        this.requester = requester;
        this.department = department;
        this.itemName = itemName;
        this.quantity = quantity;
        this.supplierId = supplierId;
        this.totalAmount = totalAmount;
        this.status = status;
        this.rejectionReason = rejectionReason;
        this.budgetDebited = false;
        this.createdAt = OffsetDateTime.now();
        this.updatedAt = this.createdAt;
    }

    public Long getId() {
        return id;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequester() {
        return requester;
    }

    public String getDepartment() {
        return department;
    }

    public String getItemName() {
        return itemName;
    }

    public Integer getQuantity() {
        return quantity;
    }

    public Long getSupplierId() {
        return supplierId;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public boolean isBudgetDebited() {
        return budgetDebited;
    }

    public void markApproved() {
        this.status = OrderStatus.APPROVED;
        this.rejectionReason = null;
        this.updatedAt = OffsetDateTime.now();
    }

    public void markRejected(String reason) {
        this.status = OrderStatus.REJECTED;
        this.rejectionReason = reason;
        this.updatedAt = OffsetDateTime.now();
    }

    public void markBudgetDebited() {
        this.budgetDebited = true;
        this.updatedAt = OffsetDateTime.now();
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}
