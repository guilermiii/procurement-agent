package com.portfolio.procurement.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;
import java.math.BigDecimal;

@JsonIgnoreProperties(ignoreUnknown = true)
public record OrderConfirmationPreview(
        String itemName,
        int quantity,
        Long supplierId,
        String supplierName,
        Integer deliveryDays,
        Integer maxDeliveryDays,
        BigDecimal unitPrice,
        BigDecimal totalAmount,
        ExpenseType expenseType,
        ApproverRole expectedApproverRole,
        OrderStatus predictedStatus,
        String ruleTriggered,
        String beneficiaryTeam,
        String justification,
        boolean multiTurn) {

    public boolean requiresConfirmation() {
        return predictedStatus == OrderStatus.PENDING_APPROVAL
                || (multiTurn && predictedStatus == OrderStatus.APPROVED);
    }
}
