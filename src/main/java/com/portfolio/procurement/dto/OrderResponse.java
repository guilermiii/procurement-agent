package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record OrderResponse(
        Long id,
        String idempotencyKey,
        String requester,
        String department,
        String itemName,
        Integer quantity,
        Long supplierId,
        BigDecimal totalAmount,
        OrderStatus status,
        String rejectionReason,
        boolean budgetDebited,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt
) {
    public static OrderResponse from(PurchaseOrder order) {
        return new OrderResponse(
                order.getId(),
                order.getIdempotencyKey(),
                order.getRequester(),
                order.getDepartment(),
                order.getItemName(),
                order.getQuantity(),
                order.getSupplierId(),
                order.getTotalAmount(),
                order.getStatus(),
                order.getRejectionReason(),
                order.isBudgetDebited(),
                order.getCreatedAt(),
                order.getUpdatedAt()
        );
    }
}
