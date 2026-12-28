package com.portfolio.procurement.dto;

import jakarta.validation.constraints.NotBlank;
import java.util.UUID;

public record AgentOrderRequest(String requester, @NotBlank String message, UUID conversationId) {

    public AgentOrderRequest(String requester, String message) {
        this(requester, message, null);
    }
}
