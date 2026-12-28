package com.portfolio.procurement.dto;

import jakarta.validation.constraints.NotBlank;

public record AgentOrderRequest(String requester, @NotBlank String message) {}
