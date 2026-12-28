package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.portfolio.procurement.agent.CostTracker;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class CostTrackerTest {

    private final CostTracker costTracker = new CostTracker();

    @Test
    void shouldEstimateDeepSeekCostAccurately() {
        BigDecimal cost = costTracker.estimateCostUsd(1_000_000, 1_000_000);
        assertThat(cost).isEqualByComparingTo("1.370000");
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
