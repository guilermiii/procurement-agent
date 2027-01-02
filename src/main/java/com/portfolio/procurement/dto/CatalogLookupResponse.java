package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.ItemCategory;
import java.math.BigDecimal;

public record CatalogLookupResponse(
        Long id,
        String itemName,
        ItemCategory category,
        String capabilityKey,
        BillingCycle billingCycle,
        DataClassification dataClassification,
        boolean sanctioned,
        BigDecimal referenceUnitPrice,
        ExpenseType expenseType,
        Integer availableInternalQuantity,
        Long activeQuotesCount) {

    public CatalogLookupResponse redactForOperational() {
        return new CatalogLookupResponse(
                id,
                itemName,
                category,
                capabilityKey,
                billingCycle,
                dataClassification,
                sanctioned,
                null,
                null,
                null,
                null);
    }
}
