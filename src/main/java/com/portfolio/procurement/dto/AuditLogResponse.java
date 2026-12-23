package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.AuditLog;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record AuditLogResponse(
        Long id,
        Long purchaseOrderId,
        String requester,
        Long supplierId,
        String decision,
        String ruleTriggered,
        String agentJustification,
        int promptTokens,
        int completionTokens,
        BigDecimal estimatedCostUsd,
        OffsetDateTime createdAt
) {
    public static AuditLogResponse from(AuditLog log) {
        return new AuditLogResponse(
                log.getId(),
                log.getPurchaseOrderId(),
                log.getRequester(),
                log.getSupplierId(),
                log.getDecision(),
                log.getRuleTriggered(),
                log.getAgentJustification(),
                log.getPromptTokens(),
                log.getCompletionTokens(),
                log.getEstimatedCostUsd(),
                log.getCreatedAt()
        );
    }
}
