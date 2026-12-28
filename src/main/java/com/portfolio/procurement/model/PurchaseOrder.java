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

    @Column(name = "beneficiary_team", length = 100)
    private String beneficiaryTeam;

    @Column(name = "catalog_item_id")
    private Long catalogItemId;

    @Column(name = "item_name", nullable = false, length = 200)
    private String itemName;

    @Column(nullable = false)
    private Integer quantity;

    @Column(name = "max_delivery_days")
    private Integer maxDeliveryDays;

    @Column(name = "supplier_id")
    private Long supplierId;

    @Column(name = "unit_price", nullable = false, precision = 14, scale = 2)
    private BigDecimal unitPrice = BigDecimal.ZERO;

    @Column(name = "total_amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal totalAmount;

    @Enumerated(EnumType.STRING)
    @Column(name = "expense_type", length = 20)
    private ExpenseType expenseType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private OrderStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "required_approver_role", length = 30)
    private ApproverRole requiredApproverRole;

    @Column(name = "approved_by", length = 120)
    private String approvedBy;

    @Enumerated(EnumType.STRING)
    @Column(name = "approved_role", length = 30)
    private ApproverRole approvedRole;

    @Column(name = "rule_triggered", length = 100)
    private String ruleTriggered;

    @Column(name = "rejection_reason", columnDefinition = "TEXT")
    private String rejectionReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "budget_state", nullable = false, length = 20)
    private BudgetState budgetState = BudgetState.NONE;

    @Column(name = "hold_expires_at")
    private OffsetDateTime holdExpiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();

    protected PurchaseOrder() {}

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
        this(
                idempotencyKey,
                requester,
                department,
                null,
                itemName,
                quantity,
                null,
                supplierId,
                BigDecimal.ZERO,
                totalAmount,
                null,
                status,
                null,
                rejectionReason,
                OffsetDateTime.now());
    }

    public PurchaseOrder(
            String idempotencyKey,
            String requester,
            String department,
            Long catalogItemId,
            String itemName,
            Integer quantity,
            Integer maxDeliveryDays,
            Long supplierId,
            BigDecimal unitPrice,
            BigDecimal totalAmount,
            ExpenseType expenseType,
            OrderStatus status,
            String ruleTriggered,
            String rejectionReason,
            OffsetDateTime now) {
        this.idempotencyKey = idempotencyKey;
        this.requester = requester;
        this.department = department;
        this.catalogItemId = catalogItemId;
        this.itemName = itemName;
        this.quantity = quantity;
        this.maxDeliveryDays = maxDeliveryDays;
        this.supplierId = supplierId;
        this.unitPrice = unitPrice != null ? unitPrice : BigDecimal.ZERO;
        this.totalAmount = totalAmount != null ? totalAmount : BigDecimal.ZERO;
        this.expenseType = expenseType;
        this.status = status;
        this.ruleTriggered = ruleTriggered;
        this.rejectionReason = rejectionReason;
        this.budgetState = BudgetState.NONE;
        this.createdAt = now;
        this.updatedAt = now;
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

    public String getBeneficiaryTeam() {
        return beneficiaryTeam;
    }

    public void setBeneficiaryTeam(String beneficiaryTeam) {
        if (beneficiaryTeam == null || beneficiaryTeam.isBlank()) {
            this.beneficiaryTeam = null;
            return;
        }
        String sanitized = beneficiaryTeam.replace('\r', ' ').replace('\n', ' ').trim();
        this.beneficiaryTeam = sanitized.length() > 100 ? sanitized.substring(0, 100) : sanitized;
    }

    public Long getCatalogItemId() {
        return catalogItemId;
    }

    public String getItemName() {
        return itemName;
    }

    public Integer getQuantity() {
        return quantity;
    }

    public Integer getMaxDeliveryDays() {
        return maxDeliveryDays;
    }

    public Long getSupplierId() {
        return supplierId;
    }

    public BigDecimal getUnitPrice() {
        return unitPrice;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public ExpenseType getExpenseType() {
        return expenseType;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public ApproverRole getRequiredApproverRole() {
        return requiredApproverRole;
    }

    public void setRequiredApproverRole(ApproverRole requiredApproverRole) {
        this.requiredApproverRole = requiredApproverRole;
    }

    public String getApprovedBy() {
        return approvedBy;
    }

    public ApproverRole getApprovedRole() {
        return approvedRole;
    }

    public void recordDecisionBy(String approver, ApproverRole role) {
        recordDecisionBy(approver, role, OffsetDateTime.now());
    }

    public void recordDecisionBy(String approver, ApproverRole role, OffsetDateTime now) {
        this.approvedBy = approver;
        this.approvedRole = role;
        this.updatedAt = now;
    }

    public String getRuleTriggered() {
        return ruleTriggered;
    }

    public String getRejectionReason() {
        return rejectionReason;
    }

    public BudgetState getBudgetState() {
        return budgetState;
    }

    public boolean isBudgetDebited() {
        return budgetState == BudgetState.DEBITED;
    }

    public void markApproved() {
        markApproved(OffsetDateTime.now());
    }

    public void markApproved(OffsetDateTime now) {
        this.status = OrderStatus.APPROVED;
        this.rejectionReason = null;
        this.updatedAt = now;
    }

    public void markRejected(String reason) {
        markRejected(reason, OffsetDateTime.now());
    }

    public void markRejected(String reason, OffsetDateTime now) {
        this.status = OrderStatus.REJECTED;
        this.rejectionReason = reason;
        this.updatedAt = now;
    }

    public void markBudgetState(BudgetState state) {
        markBudgetState(state, OffsetDateTime.now());
    }

    public void markBudgetState(BudgetState state, OffsetDateTime now) {
        this.budgetState = state;
        this.updatedAt = now;
    }

    public void markBudgetDebited() {
        markBudgetDebited(OffsetDateTime.now());
    }

    public void markBudgetDebited(OffsetDateTime now) {
        this.budgetState = BudgetState.DEBITED;
        this.updatedAt = now;
    }

    public OffsetDateTime getHoldExpiresAt() {
        return holdExpiresAt;
    }

    public void setHoldExpiresAt(OffsetDateTime holdExpiresAt) {
        this.holdExpiresAt = holdExpiresAt;
    }

    public void markExpiredHold(String reason, String ruleTriggered, OffsetDateTime now) {
        this.status = OrderStatus.REJECTED;
        this.budgetState = BudgetState.RELEASED;
        this.rejectionReason = reason;
        this.ruleTriggered = ruleTriggered;
        this.updatedAt = now;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}
