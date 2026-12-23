package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

@Entity
@Table(name = "budgets")
public class Budget {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 50)
    private String department;

    @Column(name = "available_budget", nullable = false, precision = 12, scale = 2)
    private BigDecimal availableBudget;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt = OffsetDateTime.now();

    protected Budget() {
    }

    public Budget(String department, BigDecimal availableBudget) {
        this.department = department;
        this.availableBudget = availableBudget;
        this.updatedAt = OffsetDateTime.now();
    }

    public Long getId() {
        return id;
    }

    public String getDepartment() {
        return department;
    }

    public BigDecimal getAvailableBudget() {
        return availableBudget;
    }

    public void debit(BigDecimal amount) {
        this.availableBudget = this.availableBudget.subtract(amount);
        this.updatedAt = OffsetDateTime.now();
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }
}
