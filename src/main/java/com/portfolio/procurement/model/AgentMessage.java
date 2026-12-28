package com.portfolio.procurement.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "agent_messages")
public class AgentMessage {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "conversation_id", nullable = false, updatable = false)
    private UUID conversationId;

    @Column(name = "idempotency_key", nullable = false, length = 100)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "role", nullable = false, length = 20)
    private AgentMessageRole role;

    @Column(name = "content", nullable = false, columnDefinition = "TEXT")
    private String content;

    @Enumerated(EnumType.STRING)
    @Column(name = "response_mode", length = 20)
    private AgentResponseMode responseMode;

    @Column(name = "purchase_order_id")
    private Long purchaseOrderId;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "structured_payload", columnDefinition = "jsonb")
    private String structuredPayload;

    @Column(name = "prompt_tokens", nullable = false)
    private int promptTokens;

    @Column(name = "completion_tokens", nullable = false)
    private int completionTokens;

    @Column(name = "estimated_cost_usd", nullable = false, precision = 10, scale = 6)
    private BigDecimal estimatedCostUsd;

    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    protected AgentMessage() {}

    public AgentMessage(
            UUID conversationId,
            String idempotencyKey,
            AgentMessageRole role,
            String content,
            AgentResponseMode responseMode,
            Long purchaseOrderId,
            String structuredPayload,
            int promptTokens,
            int completionTokens,
            BigDecimal estimatedCostUsd,
            OffsetDateTime createdAt) {
        this.conversationId = conversationId;
        this.idempotencyKey = idempotencyKey;
        this.role = role;
        this.content = content;
        this.responseMode = responseMode;
        this.purchaseOrderId = purchaseOrderId;
        this.structuredPayload = structuredPayload;
        this.promptTokens = promptTokens;
        this.completionTokens = completionTokens;
        this.estimatedCostUsd = estimatedCostUsd != null ? estimatedCostUsd : BigDecimal.ZERO;
        this.createdAt = createdAt;
    }

    public Long getId() {
        return id;
    }

    public UUID getConversationId() {
        return conversationId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public AgentMessageRole getRole() {
        return role;
    }

    public String getContent() {
        return content;
    }

    public AgentResponseMode getResponseMode() {
        return responseMode;
    }

    public Long getPurchaseOrderId() {
        return purchaseOrderId;
    }

    public String getStructuredPayload() {
        return structuredPayload;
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
