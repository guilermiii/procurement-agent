package com.portfolio.procurement.dto;

import com.portfolio.procurement.model.AgentConversation;
import com.portfolio.procurement.model.AgentConversationStatus;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public record ConversationDetailResponse(
        UUID conversationId,
        String department,
        AgentConversationStatus status,
        OffsetDateTime expiresAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        List<ConversationMessageResponse> messages) {

    public static ConversationDetailResponse from(
            AgentConversation conversation, List<ConversationMessageResponse> messages) {
        return new ConversationDetailResponse(
                conversation.getId(),
                conversation.getDepartment(),
                conversation.getStatus(),
                conversation.getExpiresAt(),
                conversation.getCreatedAt(),
                conversation.getUpdatedAt(),
                messages != null ? List.copyOf(messages) : List.of());
    }
}
