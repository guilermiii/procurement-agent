package com.portfolio.procurement.service;

import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;

@Service
public class PolicyService {

    public static final String ALLOWED_DEPARTMENT = "TI";
    public static final BigDecimal AUTO_APPROVAL_LIMIT = new BigDecimal("500.00");
    public static final BigDecimal HUMAN_APPROVAL_LIMIT = new BigDecimal("5000.00");

    public record PolicyDecision(OrderStatus status, String ruleTriggered, String reason) {
    }

    public PolicyDecision evaluate(String department, Supplier supplier, Budget budget, BigDecimal totalAmount) {
        if (!ALLOWED_DEPARTMENT.equalsIgnoreCase(department)) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    "DEPARTMENT_NOT_ALLOWED",
                    "Apenas o departamento TI e permitido no MVP");
        }

        if (supplier.getStatus() != SupplierStatus.ACTIVE) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    "SUPPLIER_BLOCKED",
                    "Fornecedor bloqueado nao pode receber pedidos");
        }

        if (totalAmount.compareTo(HUMAN_APPROVAL_LIMIT) > 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    "EXCEEDS_MAX_LIMIT",
                    "Valor acima do limite maximo permitido no MVP (R$ 5.000,00)");
        }

        if (totalAmount.compareTo(budget.getAvailableBudget()) > 0) {
            return new PolicyDecision(
                    OrderStatus.REJECTED,
                    "INSUFFICIENT_BUDGET",
                    "Orçamento insuficiente");
        }

        if (totalAmount.compareTo(AUTO_APPROVAL_LIMIT) <= 0) {
            return new PolicyDecision(
                    OrderStatus.APPROVED,
                    "AUTO_APPROVAL_UP_TO_500",
                    null);
        }

        return new PolicyDecision(
                OrderStatus.PENDING_APPROVAL,
                "HUMAN_APPROVAL_UP_TO_5000",
                null);
    }
}
