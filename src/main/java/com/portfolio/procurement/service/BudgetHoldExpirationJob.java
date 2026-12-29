package com.portfolio.procurement.service;

import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.observability.ProcurementMetrics;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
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
    @BusinessRule(
            id = "RN-17",
            title = "Expiracao automatica de Budget Hold por TTL",
            phase = "TTL_JOB",
            summary =
                    "Varre reservas vencidas com FOR UPDATE SKIP LOCKED, agrupa por bucket em ordem deterministica, libera saldo e audita EXPIRED.",
            codes = {RuleCode.BUDGET_HOLD_EXPIRED})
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

        // Group by canonical (UPPER(department), expenseType) and lock in deterministic ascending
        // order to prevent cross-transaction deadlocks on budgets.
        Map<BudgetBucketKey, List<PurchaseOrder>> byBucket = new TreeMap<>();
        for (PurchaseOrder order : expiredOrders) {
            BudgetBucketKey key =
                    new BudgetBucketKey(
                            normalizeDepartment(order.getDepartment()), order.getExpenseType());
            byBucket.computeIfAbsent(key, ignored -> new ArrayList<>()).add(order);
        }

        for (Map.Entry<BudgetBucketKey, List<PurchaseOrder>> entry : byBucket.entrySet()) {
            BudgetBucketKey bucketKey = entry.getKey();
            List<PurchaseOrder> bucketOrders = entry.getValue();

            Budget budget =
                    budgetRepository
                            .findByDepartmentAndExpenseTypeForUpdate(
                                    bucketKey.department(), bucketKey.expenseType())
                            .orElseThrow(
                                    () ->
                                            new ResourceNotFoundException(
                                                    "Orcamento do departamento "
                                                            + bucketKey.department()
                                                            + "/"
                                                            + bucketKey.expenseType()
                                                            + " nao encontrado"));

            BigDecimal totalToRelease =
                    bucketOrders.stream()
                            .map(PurchaseOrder::getTotalAmount)
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
            budget.releaseReservation(totalToRelease);
            budgetRepository.save(budget);

            for (PurchaseOrder order : bucketOrders) {
                order.markExpiredHold(
                        EXPIRATION_REASON, OrderService.RULE_BUDGET_HOLD_EXPIRED, now);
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
        }

        log.info(
                "Expired {} overdue budget hold(s) across {} bucket(s)",
                expiredOrders.size(),
                byBucket.size());
        return expiredOrders.size();
    }

    private static String normalizeDepartment(String rawDepartment) {
        String trimmed =
                rawDepartment != null && !rawDepartment.isBlank()
                        ? rawDepartment.trim()
                        : PolicyService.ALLOWED_DEPARTMENT;
        return trimmed.toUpperCase(Locale.ROOT);
    }

    private record BudgetBucketKey(String department, ExpenseType expenseType)
            implements Comparable<BudgetBucketKey> {
        @Override
        public int compareTo(BudgetBucketKey other) {
            int deptCompare = this.department.compareTo(other.department);
            if (deptCompare != 0) {
                return deptCompare;
            }
            return this.expenseType.name().compareTo(other.expenseType.name());
        }
    }
}
