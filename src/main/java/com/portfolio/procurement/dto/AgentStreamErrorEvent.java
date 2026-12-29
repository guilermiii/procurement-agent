package com.portfolio.procurement.dto;

import java.time.Instant;

public record AgentStreamErrorEvent(
        int status,
        String error,
        String message,
        String ruleTriggered,
        Instant timestamp,
        String traceId,
        String spanId) {

    public AgentStreamErrorEvent(
            int status,
            String error,
            String message,
            Instant timestamp,
            String traceId,
            String spanId) {
        this(status, error, message, null, timestamp, traceId, spanId);
    }
}
