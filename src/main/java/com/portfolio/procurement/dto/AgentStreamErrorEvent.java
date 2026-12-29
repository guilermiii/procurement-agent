package com.portfolio.procurement.dto;

import java.time.Instant;

public record AgentStreamErrorEvent(
        int status,
        String error,
        String message,
        Instant timestamp,
        String traceId,
        String spanId) {}
