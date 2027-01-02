package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.BudgetState;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.security.OperationalRedactionSupport;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record OrderResponse(
        Long id,
        String idempotencyKey,
        String requester,
        String department,
        String beneficiaryTeam,
        Long catalogItemId,
        String itemName,
        Integer quantity,
        Integer maxDeliveryDays,
        Long supplierId,
        BigDecimal unitPrice,
        BigDecimal totalAmount,
        ExpenseType expenseType,
        OrderStatus status,
        ApproverRole requiredApproverRole,
        String approvedBy,
        ApproverRole approvedRole,
        String ruleTriggered,
        String rejectionReason,
        BudgetState budgetState,
        OffsetDateTime holdExpiresAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
    public static OrderResponse from(PurchaseOrder order) {
        return new OrderResponse(
                order.getId(),
                order.getIdempotencyKey(),
                order.getRequester(),
                order.getDepartment(),
                order.getBeneficiaryTeam(),
                order.getCatalogItemId(),
                order.getItemName(),
                order.getQuantity(),
                order.getMaxDeliveryDays(),
                order.getSupplierId(),
                order.getUnitPrice(),
                order.getTotalAmount(),
                order.getExpenseType(),
                order.getStatus(),
                order.getRequiredApproverRole(),
                order.getApprovedBy(),
                order.getApprovedRole(),
                order.getRuleTriggered(),
                order.getRejectionReason(),
                order.getBudgetState(),
                order.getHoldExpiresAt(),
                order.getCreatedAt(),
                order.getUpdatedAt());
    }

    public OrderResponse redactForOperational() {
        String redactedReason =
                OperationalRedactionSupport.redactRejectionReason(ruleTriggered, rejectionReason);
        return new OrderResponse(
                id,
                idempotencyKey,
                requester,
                department,
                beneficiaryTeam,
                catalogItemId,
                itemName,
                quantity,
                maxDeliveryDays,
                supplierId,
                unitPrice,
                totalAmount,
                expenseType,
                status,
                requiredApproverRole,
                approvedBy,
                approvedRole,
                ruleTriggered,
                redactedReason,
                budgetState,
                holdExpiresAt,
                createdAt,
                updatedAt);
    }
}
