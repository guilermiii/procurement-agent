package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ItemCategory;
import java.math.BigDecimal;

public record QuoteManagementResponse(
        Long id,
        Long supplierId,
        Long catalogItemId,
        String itemName,
        ItemCategory category,
        BillingCycle billingCycle,
        DataClassification dataClassification,
        boolean sanctioned,
        BigDecimal unitPrice,
        BigDecimal annualTcv,
        Integer deliveryDays,
        boolean infosecEligible) {}
