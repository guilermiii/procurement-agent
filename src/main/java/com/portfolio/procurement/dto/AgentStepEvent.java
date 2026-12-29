package com.portfolio.procurement.dto;

import java.time.Instant;

public record AgentStepEvent(
        String step,
        String label,
        String status,
        Instant timestamp,
        String traceId,
        String spanId) {}
