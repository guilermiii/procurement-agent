package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.AgentMessage;
import com.portfolio.procurement.model.AgentMessageRole;
import com.portfolio.procurement.model.AgentResponseMode;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record ConversationMessageResponse(
        Long id,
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

    public static ConversationMessageResponse from(AgentMessage message) {
        return new ConversationMessageResponse(
                message.getId(),
                message.getIdempotencyKey(),
                message.getRole(),
                message.getContent(),
                message.getResponseMode(),
                message.getPurchaseOrderId(),
                message.getStructuredPayload(),
                message.getPromptTokens(),
                message.getCompletionTokens(),
                message.getEstimatedCostUsd(),
                message.getCreatedAt());
    }
}
