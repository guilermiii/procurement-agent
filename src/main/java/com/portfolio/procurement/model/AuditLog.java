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
@Table(name = "audit_logs")
public class AuditLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "purchase_order_id")
    private Long purchaseOrderId;

    @Column(nullable = false, length = 120)
    private String requester;

    @Column(name = "supplier_id")
    private Long supplierId;

    @Column(nullable = false, length = 30)
    private String decision;

    @Column(name = "rule_triggered", nullable = false, length = 100)
    private String ruleTriggered;

    @Column(name = "agent_justification", columnDefinition = "TEXT")
    private String agentJustification;

    @Column(name = "prompt_tokens", nullable = false)
    private int promptTokens;

    @Column(name = "completion_tokens", nullable = false)
    private int completionTokens;

    @Column(name = "estimated_cost_usd", nullable = false, precision = 10, scale = 6)
    private BigDecimal estimatedCostUsd;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt = OffsetDateTime.now();

    protected AuditLog() {
    }

    public AuditLog(
            Long purchaseOrderId,
            String requester,
            Long supplierId,
            String decision,
            String ruleTriggered,
            String agentJustification,
            int promptTokens,
            int completionTokens,
            BigDecimal estimatedCostUsd) {
        this.purchaseOrderId = purchaseOrderId;
        this.requester = requester;
        this.supplierId = supplierId;
        this.decision = decision;
        this.ruleTriggered = ruleTriggered;
        this.agentJustification = agentJustification;
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.estimatedCostUsd = estimatedCostUsd != null ? estimatedCostUsd : BigDecimal.ZERO;
        this.createdAt = OffsetDateTime.now();
    }

    public Long getId() {
        return id;
    }

    public Long getPurchaseOrderId() {
        return purchaseOrderId;
    }

    public String getRequester() {
        return requester;
    }

    public Long getSupplierId() {
        return supplierId;
    }

    public String getDecision() {
        return decision;
    }

    public String getRuleTriggered() {
        return ruleTriggered;
    }

    public String getAgentJustification() {
        return agentJustification;
    }

    public int getPromptTokens() {
        return promptTokens;
    }

    public int getCompletionTokens() {
        return completionTokens;
    }

    public BigDecimal getEstimatedCostUsd() {
        return estimatedCostUsd;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
