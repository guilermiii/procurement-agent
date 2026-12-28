package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.model.AgentConversationStatus;
import java.time.OffsetDateTime;
import java.util.UUID;

public record ConversationSummaryResponse(
        UUID conversationId,
        String department,
        AgentConversationStatus status,
        OffsetDateTime expiresAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static ConversationSummaryResponse from(AgentConversation conversation) {
        return new ConversationSummaryResponse(
                conversation.getId(),
                conversation.getDepartment(),
                conversation.getStatus(),
                conversation.getExpiresAt(),
                conversation.getCreatedAt(),
                conversation.getUpdatedAt());
    }
}
