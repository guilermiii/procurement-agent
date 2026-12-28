package com.portfolio.procurement.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;

public record UpdateQuoteRequest(
        @Positive @Digits(integer = 12, fraction = 2) BigDecimal unitPrice,
        @PositiveOrZero Integer deliveryDays) {}
