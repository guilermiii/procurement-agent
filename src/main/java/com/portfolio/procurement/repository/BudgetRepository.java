package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.ExpenseType;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface BudgetRepository extends JpaRepository<Budget, Long> {
    List<Budget> findByDepartmentIgnoreCaseOrderByExpenseTypeAsc(String department);

    Optional<Budget> findByDepartmentIgnoreCaseAndExpenseType(
            String department, ExpenseType expenseType);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query(
            "SELECT b FROM Budget b WHERE UPPER(b.department) = UPPER(:department) AND b.expenseType = :expenseType")
    Optional<Budget> findByDepartmentAndExpenseTypeForUpdate(
            @Param("department") String department, @Param("expenseType") ExpenseType expenseType);
}
