package com.portfolio.procurement.agent;

import com.portfolio.procurement.observability.ProcurementMetrics;
import java.math.BigDecimal;
import java.math.RoundingMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

@Component
public class CostTracker {

    // DeepSeek chat approximate pricing per 1M tokens (USD)
    private static final BigDecimal INPUT_PRICE_PER_MILLION = new BigDecimal("0.27");
    private static final BigDecimal OUTPUT_PRICE_PER_MILLION = new BigDecimal("1.10");
    private static final BigDecimal ONE_MILLION = new BigDecimal("1000000");

    private final ProcurementMetrics metrics;

    public CostTracker() {
        this(ProcurementMetrics.noop());
    }

    @Autowired
    public CostTracker(ProcurementMetrics metrics) {
        this.metrics = metrics != null ? metrics : ProcurementMetrics.noop();
    }

    public BigDecimal estimateCostUsd(int promptTokens, int completionTokens) {
        if (promptTokens < 0 || completionTokens < 0) {
            throw new IllegalArgumentException("Tokens nao podem ser negativos");
        }
        BigDecimal inputCost =
                BigDecimal.valueOf(promptTokens)
                        .multiply(INPUT_PRICE_PER_MILLION)
                        .divide(ONE_MILLION, 6, RoundingMode.HALF_UP);
        BigDecimal outputCost =
                BigDecimal.valueOf(completionTokens)
                        .multiply(OUTPUT_PRICE_PER_MILLION)
                        .divide(ONE_MILLION, 6, RoundingMode.HALF_UP);
        BigDecimal totalCost = inputCost.add(outputCost);
        return totalCost;
    }

    public BigDecimal estimateAndRecordCostUsd(int promptTokens, int completionTokens) {
        BigDecimal totalCost = estimateCostUsd(promptTokens, completionTokens);
        recordUsage(promptTokens, completionTokens, totalCost);
        return totalCost;
    }

    public void recordUsage(int promptTokens, int completionTokens, BigDecimal totalCost) {
        metrics.recordLlmTokens(promptTokens, completionTokens);
        metrics.recordLlmCostUsd(totalCost);
    }
}
