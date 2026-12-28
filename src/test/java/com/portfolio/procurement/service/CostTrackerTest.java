package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.portfolio.procurement.agent.CostTracker;
import com.portfolio.procurement.observability.ProcurementMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class CostTrackerTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CostTracker costTracker = new CostTracker(new ProcurementMetrics(registry));

    @Test
    void shouldEstimateDeepSeekCostAccuratelyWithoutMutatingMetrics() {
        BigDecimal cost = costTracker.estimateCostUsd(1_000_000, 1_000_000);
        assertThat(cost).isEqualByComparingTo("1.370000");
        assertThat(
                        registry.find(ProcurementMetrics.AGENT_LLM_TOKENS)
                                .tag("type", "prompt")
                                .counter()
                                .count())
                .isZero();
        assertThat(registry.find(ProcurementMetrics.AGENT_LLM_COST_USD).counter().count()).isZero();
    }

    @Test
    void shouldRecordMetricsExplicitlyViaEstimateAndRecordCostUsd() {
        BigDecimal cost = costTracker.estimateAndRecordCostUsd(500, 100);
        assertThat(cost).isEqualByComparingTo("0.000245");
        assertThat(
                        registry.find(ProcurementMetrics.AGENT_LLM_TOKENS)
                                .tag("type", "prompt")
                                .counter()
                                .count())
                .isEqualTo(500.0);
        assertThat(
                        registry.find(ProcurementMetrics.AGENT_LLM_TOKENS)
                                .tag("type", "completion")
                                .counter()
                                .count())
                .isEqualTo(100.0);
        assertThat(registry.find(ProcurementMetrics.AGENT_LLM_COST_USD).counter().count())
                .isEqualTo(0.000245);
    }

    @Test
    void shouldReturnZeroForZeroTokens() {
        assertThat(costTracker.estimateCostUsd(0, 0)).isEqualByComparingTo("0.000000");
    }

    @Test
    void shouldRejectNegativeTokens() {
        assertThatThrownBy(() -> costTracker.estimateCostUsd(-1, 10))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
