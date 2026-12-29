package com.portfolio.procurement.controller;

import com.portfolio.procurement.dto.BudgetResponse;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.security.JwtClaimExtractor;
import java.util.List;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/budgets")
public class BudgetController {

    private final BudgetRepository budgetRepository;
    private final JwtClaimExtractor jwtClaimExtractor;

    public BudgetController(
            BudgetRepository budgetRepository, JwtClaimExtractor jwtClaimExtractor) {
        this.budgetRepository = budgetRepository;
        this.jwtClaimExtractor = jwtClaimExtractor;
    }

    @GetMapping
    public List<BudgetResponse> getBudgets(
            @RequestParam(required = false) String department,
            JwtAuthenticationToken authentication) {
        String effectiveDepartment;
        if (jwtClaimExtractor.hasPrivilegedReadAccess(authentication)) {
            effectiveDepartment =
                    department != null && !department.isBlank()
                            ? department.trim()
                            : resolveDefaultDepartment(authentication);
        } else {
            String jwtDepartment = jwtClaimExtractor.extractDepartment(authentication.getToken());
            if (department != null
                    && !department.isBlank()
                    && !department.trim().equalsIgnoreCase(jwtDepartment)) {
                throw new AccessDeniedException("Acesso negado ao orcamento de outro departamento");
            }
            effectiveDepartment = jwtDepartment;
        }
        return budgetRepository
                .findByDepartmentIgnoreCaseOrderByExpenseTypeAsc(effectiveDepartment)
                .stream()
                .map(BudgetResponse::from)
                .toList();
    }

    private String resolveDefaultDepartment(JwtAuthenticationToken authentication) {
        String claimDept =
                authentication.getToken().getClaimAsString(JwtClaimExtractor.CLAIM_DEPARTMENT_ID);
        return claimDept != null && !claimDept.isBlank() ? claimDept.trim() : "TI";
    }
}
