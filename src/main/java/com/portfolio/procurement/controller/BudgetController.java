package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.BudgetResponse;
import com.portfolio.procurement.repository.BudgetRepository;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/budgets")
public class BudgetController {

    private final BudgetRepository budgetRepository;

    public BudgetController(BudgetRepository budgetRepository) {
        this.budgetRepository = budgetRepository;
    }

    @GetMapping
    public List<BudgetResponse> getBudgets(@RequestParam(defaultValue = "TI") String department) {
        return budgetRepository
                .findByDepartmentIgnoreCaseOrderByExpenseTypeAsc(department.trim())
                .stream()
                .map(BudgetResponse::from)
                .toList();
    }
}
