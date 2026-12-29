package com.portfolio.procurement.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

@JsonIgnoreProperties(ignoreUnknown = true)
public record AgentOrderRequest(
        String requester,
        @NotBlank @Size(max = 2000) String message,
        UUID conversationId,
        boolean requireConfirmationPreview) {

    public AgentOrderRequest(String requester, String message) {
        this(requester, message, null, false);
    }

    public AgentOrderRequest(String requester, String message, UUID conversationId) {
        this(requester, message, conversationId, false);
    }
}
