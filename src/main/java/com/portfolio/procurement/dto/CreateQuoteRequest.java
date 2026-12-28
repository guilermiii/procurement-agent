package com.portfolio.procurement.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import java.math.BigDecimal;

public record CreateQuoteRequest(
        @NotNull Long catalogItemId,
        @NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal unitPrice,
        @NotNull @PositiveOrZero Integer deliveryDays) {}
