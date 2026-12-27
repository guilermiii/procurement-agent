package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Entity
@Table(name = "budgets")
public class Budget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String department;

    @Enumerated(EnumType.STRING)
    @Column(name = "expense_type", nullable = false, length = 20)
    private ExpenseType expenseType;

    @Column(name = "total_budget", nullable = false, precision = 14, scale = 2)
    private BigDecimal totalBudget;

    @Column(name = "reserved_budget", nullable = false, precision = 14, scale = 2)
    private BigDecimal reservedBudget;

    @Column(name = "spent_budget", nullable = false, precision = 14, scale = 2)
    private BigDecimal spentBudget;

    @Column(name = "available_budget", nullable = false, precision = 14, scale = 2)
    private BigDecimal availableBudget;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now(ZoneOffset.UTC);

    protected Budget() {
    }

    public Budget(String department, ExpenseType expenseType, BigDecimal totalBudget) {
        this.department = department;
        this.expenseType = expenseType;
        this.totalBudget = totalBudget;
        this.reservedBudget = BigDecimal.ZERO;
        this.spentBudget = BigDecimal.ZERO;
        this.availableBudget = totalBudget;
        this.updatedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public Long getId() {
        return id;
    }

    public String getDepartment() {
        return department;
    }

    public ExpenseType getExpenseType() {
        return expenseType;
    }

    public BigDecimal getTotalBudget() {
        return totalBudget;
    }

    public BigDecimal getReservedBudget() {
        return reservedBudget;
    }

    public BigDecimal getSpentBudget() {
        return spentBudget;
    }

    public BigDecimal getAvailableBudget() {
        return availableBudget;
    }

    public void debitAuto(BigDecimal amount) {
        this.availableBudget = this.availableBudget.subtract(amount);
        this.spentBudget = this.spentBudget.add(amount);
        this.updatedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public void reserve(BigDecimal amount) {
        this.availableBudget = this.availableBudget.subtract(amount);
        this.reservedBudget = this.reservedBudget.add(amount);
        this.updatedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public void commitReservation(BigDecimal amount) {
        this.reservedBudget = this.reservedBudget.subtract(amount);
        this.spentBudget = this.spentBudget.add(amount);
        this.updatedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public void releaseReservation(BigDecimal amount) {
        this.reservedBudget = this.reservedBudget.subtract(amount);
        this.availableBudget = this.availableBudget.add(amount);
        this.updatedAt = OffsetDateTime.now(ZoneOffset.UTC);
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}
