package com.portfolio.procurement.repository;

import com.portfolio.procurement.model.Budget;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface BudgetRepository extends JpaRepository<Budget, Long> {
    Optional<Budget> findByDepartmentIgnoreCase(String department);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT b FROM Budget b WHERE UPPER(b.department) = UPPER(:department)")
    Optional<Budget> findByDepartmentForUpdate(@Param("department") String department);
}
