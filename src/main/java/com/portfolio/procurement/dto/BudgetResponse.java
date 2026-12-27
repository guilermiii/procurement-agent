package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.ExpenseType;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record BudgetResponse(
        String department,
        ExpenseType expenseType,
        BigDecimal totalBudget,
        BigDecimal reservedBudget,
        BigDecimal spentBudget,
        BigDecimal availableBudget,
        OffsetDateTime updatedAt
) {
    public static BudgetResponse from(Budget budget) {
        return new BudgetResponse(
                budget.getDepartment(),
                budget.getExpenseType(),
                budget.getTotalBudget(),
                budget.getReservedBudget(),
                budget.getSpentBudget(),
                budget.getAvailableBudget(),
                budget.getUpdatedAt());
    }
}
