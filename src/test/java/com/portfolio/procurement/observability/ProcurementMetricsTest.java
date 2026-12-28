package com.portfolio.procurement.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class ProcurementMetricsTest {

    private SimpleMeterRegistry registry;
    private ProcurementMetrics metrics;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        metrics = new ProcurementMetrics(registry);
    }

    @Test
    void shouldRecordOrderCreatedWithTags() {
        metrics.recordOrderCreated(OrderStatus.PENDING_APPROVAL, ExpenseType.CAPEX);
        metrics.recordOrderCreated(OrderStatus.REJECTED, null);

        Counter pending =
                registry.find("procurement.orders.created")
                        .tag("status", "PENDING_APPROVAL")
                        .tag("expense_type", "CAPEX")
                        .counter();
        Counter rejected =
                registry.find("procurement.orders.created")
                        .tag("status", "REJECTED")
                        .tag("expense_type", "NONE")
                        .counter();

        assertThat(pending).isNotNull();
        assertThat(pending.count()).isEqualTo(1.0);
        assertThat(rejected).isNotNull();
        assertThat(rejected.count()).isEqualTo(1.0);
    }

    @Test
    void shouldRecordOrderRejectedWithRuleTag() {
        metrics.recordOrderRejected("SHADOW_IT_UNSANCTIONED_TOOL");
        metrics.recordOrderRejected(" ");

        Counter shadow =
                registry.find(ProcurementMetrics.ORDERS_REJECTED)
                        .tag("rule", "SHADOW_IT_UNSANCTIONED_TOOL")
                        .counter();
        Counter unknown =
                registry.find(ProcurementMetrics.ORDERS_REJECTED).tag("rule", "UNKNOWN").counter();

        assertThat(shadow).isNotNull();
        assertThat(shadow.count()).isEqualTo(1.0);
        assertThat(unknown).isNotNull();
        assertThat(unknown.count()).isEqualTo(1.0);
    }

    @Test
    void shouldRecordBudgetHoldExpired() {
        metrics.recordBudgetHoldExpired();
        metrics.recordBudgetHoldExpired();

        Counter counter = registry.find("procurement.budget_holds.expired").counter();
        assertThat(counter).isNotNull();
        assertThat(counter.count()).isEqualTo(2.0);
    }

    @Test
    void shouldRecordApprovalDecisionsWithTags() {
        metrics.recordApprovalDecision("APPROVED", ApproverRole.IT_MANAGER);
        metrics.recordApprovalDecision("REJECTED", ApproverRole.IT_DIRECTOR);

        Counter approved =
                registry.find("procurement.approvals.decisions")
                        .tag("decision", "APPROVED")
                        .tag("role", "IT_MANAGER")
                        .counter();
        Counter rejected =
                registry.find("procurement.approvals.decisions")
                        .tag("decision", "REJECTED")
                        .tag("role", "IT_DIRECTOR")
                        .counter();

        assertThat(approved).isNotNull();
        assertThat(approved.count()).isEqualTo(1.0);
        assertThat(rejected).isNotNull();
        assertThat(rejected.count()).isEqualTo(1.0);
    }

    @Test
    void shouldRecordLlmTokensAndCostUsd() {
        metrics.recordLlmTokens(120, 45);
        metrics.recordLlmCostUsd(new BigDecimal("0.000082"));

        Counter prompt =
                registry.find("procurement.agent.llm.tokens").tag("type", "prompt").counter();
        Counter completion =
                registry.find("procurement.agent.llm.tokens").tag("type", "completion").counter();
        Counter cost = registry.find("procurement.agent.llm.cost_usd").counter();

        assertThat(prompt).isNotNull();
        assertThat(prompt.count()).isEqualTo(120.0);
        assertThat(completion).isNotNull();
        assertThat(completion.count()).isEqualTo(45.0);
        assertThat(cost).isNotNull();
        assertThat(cost.count()).isEqualTo(0.000082);
    }
}
