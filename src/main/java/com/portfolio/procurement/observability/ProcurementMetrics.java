package com.portfolio.procurement.observability;

import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;

@Component
public class ProcurementMetrics {

    public static final String ORDERS_CREATED = "procurement.orders.created";
    public static final String ORDERS_REJECTED = "procurement.orders.rejected";
    public static final String BUDGET_HOLDS_EXPIRED = "procurement.budget_holds.expired";
    public static final String APPROVALS_DECISIONS = "procurement.approvals.decisions";
    public static final String AGENT_LLM_TOKENS = "procurement.agent.llm.tokens";
    public static final String AGENT_LLM_COST_USD = "procurement.agent.llm.cost_usd";

    private final MeterRegistry meterRegistry;
    private final Counter budgetHoldsExpiredCounter;
    private final Counter promptTokensCounter;
    private final Counter completionTokensCounter;
    private final Counter llmCostUsdCounter;

    public ProcurementMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
        this.budgetHoldsExpiredCounter =
                Counter.builder(BUDGET_HOLDS_EXPIRED)
                        .description("Total de reservas de orcamento expiradas por TTL")
                        .register(meterRegistry);
        this.promptTokensCounter =
                Counter.builder(AGENT_LLM_TOKENS)
                        .description("Total de tokens consumidos pelo agente LLM")
                        .tag("type", "prompt")
                        .register(meterRegistry);
        this.completionTokensCounter =
                Counter.builder(AGENT_LLM_TOKENS)
                        .description("Total de tokens consumidos pelo agente LLM")
                        .tag("type", "completion")
                        .register(meterRegistry);
        this.llmCostUsdCounter =
                Counter.builder(AGENT_LLM_COST_USD)
                        .description("Custo acumulado estimado em USD das chamadas ao agente LLM")
                        .register(meterRegistry);
    }

    public static ProcurementMetrics noop() {
        return new ProcurementMetrics(new SimpleMeterRegistry());
    }

    public void recordOrderCreated(OrderStatus status, ExpenseType expenseType) {
        Counter.builder(ORDERS_CREATED)
                .description("Total de pedidos de compra criados")
                .tag("status", status != null ? status.name() : "UNKNOWN")
                .tag("expense_type", expenseType != null ? expenseType.name() : "NONE")
                .register(meterRegistry)
                .increment();
    }

    public void recordOrderRejected(String ruleTriggered) {
        Counter.builder(ORDERS_REJECTED)
                .description("Total de pedidos rejeitados por regra de negocio")
                .tag(
                        "rule",
                        ruleTriggered != null && !ruleTriggered.isBlank()
                                ? ruleTriggered.trim()
                                : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordBudgetHoldExpired() {
        budgetHoldsExpiredCounter.increment();
    }

    public void recordApprovalDecision(String decision, ApproverRole role) {
        Counter.builder(APPROVALS_DECISIONS)
                .description("Total de decisoes de aprovacao humana")
                .tag("decision", decision != null ? decision : "UNKNOWN")
                .tag("role", role != null ? role.name() : "UNKNOWN")
                .register(meterRegistry)
                .increment();
    }

    public void recordLlmTokens(int promptTokens, int completionTokens) {
        if (promptTokens > 0) {
            promptTokensCounter.increment(promptTokens);
        }
        if (completionTokens > 0) {
            completionTokensCounter.increment(completionTokens);
        }
    }

    public void recordLlmCostUsd(BigDecimal costUsd) {
        if (costUsd != null && costUsd.signum() > 0) {
            llmCostUsdCounter.increment(costUsd.doubleValue());
        }
    }
}
