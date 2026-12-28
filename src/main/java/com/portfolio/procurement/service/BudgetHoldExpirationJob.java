package com.portfolio.procurement.service;

import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.observability.ProcurementMetrics;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
public class BudgetHoldExpirationJob {

    public static final String SYSTEM_REQUESTER = "system:budget-hold-expiration";
    public static final String EXPIRATION_REASON = "Budget hold expired after TTL";
    public static final String DECISION_EXPIRED = "EXPIRED";

    private static final Logger log = LoggerFactory.getLogger(BudgetHoldExpirationJob.class);

    private final PurchaseOrderRepository orderRepository;
    private final BudgetRepository budgetRepository;
    private final AuditService auditService;
    private final Clock clock;
    private final boolean enabled;
    private final int batchSize;
    private final ProcurementMetrics metrics;

    public BudgetHoldExpirationJob(
            PurchaseOrderRepository orderRepository,
            BudgetRepository budgetRepository,
            AuditService auditService,
            Clock clock,
            boolean enabled,
            int batchSize) {
        this(
                orderRepository,
                budgetRepository,
                auditService,
                clock,
                enabled,
                batchSize,
                ProcurementMetrics.noop());
    }

    @Autowired
    public BudgetHoldExpirationJob(
            PurchaseOrderRepository orderRepository,
            BudgetRepository budgetRepository,
            AuditService auditService,
            Clock clock,
            @Value("${procurement.budget-hold.enabled:true}") boolean enabled,
            @Value("${procurement.budget-hold.batch-size:50}") int batchSize,
            ProcurementMetrics metrics) {
        this.orderRepository = orderRepository;
        this.budgetRepository = budgetRepository;
        this.auditService = auditService;
        this.clock = clock;
        this.enabled = enabled;
        this.batchSize = batchSize;
        this.metrics = metrics != null ? metrics : ProcurementMetrics.noop();
    }

    @Scheduled(fixedDelayString = "${procurement.budget-hold.sweep-interval:PT5M}")
    @Transactional
    public int expireDueHolds() {
        if (!enabled) {
            return 0;
        }
        OffsetDateTime now = OffsetDateTime.now(clock);
        List<PurchaseOrder> expiredOrders =
                orderRepository.findExpiredHoldsForUpdateSkipLocked(now, batchSize);
        if (expiredOrders.isEmpty()) {
            return 0;
        }

        for (PurchaseOrder order : expiredOrders) {
            String department =
                    order.getDepartment() != null && !order.getDepartment().isBlank()
                            ? order.getDepartment().trim()
                            : PolicyService.ALLOWED_DEPARTMENT;
            Budget budget =
                    budgetRepository
                            .findByDepartmentAndExpenseTypeForUpdate(
                                    department, order.getExpenseType())
                            .orElseThrow(
                                    () ->
                                            new ResourceNotFoundException(
                                                    "Orcamento do departamento "
                                                            + department
                                                            + "/"
                                                            + order.getExpenseType()
                                                            + " nao encontrado"));

            budget.releaseReservation(order.getTotalAmount());
            budgetRepository.save(budget);

            order.markExpiredHold(EXPIRATION_REASON, OrderService.RULE_BUDGET_HOLD_EXPIRED, now);
            orderRepository.save(order);

            auditService.record(
                    order.getId(),
                    SYSTEM_REQUESTER,
                    order.getSupplierId(),
                    DECISION_EXPIRED,
                    OrderService.RULE_BUDGET_HOLD_EXPIRED,
                    EXPIRATION_REASON,
                    0,
                    0,
                    BigDecimal.ZERO);
            metrics.recordBudgetHoldExpired();
        }

        log.info("Expired {} overdue budget hold(s)", expiredOrders.size());
        return expiredOrders.size();
    }
}
