package com.portfolio.procurement.rules;

/**
 * Logical grouping of {@link RuleCode} constants emitted by the Procurement Agent platform.
 *
 * <p>HTTP/SSE error labels (such as {@code GATEWAY_TIMEOUT}, {@code CONFLICT}, or {@code
 * FORBIDDEN}) and {@code audit_logs.decision} values (such as {@code APPROVAL_DENIED} or {@code
 * AGENT_TELEMETRY}) are intentionally excluded from this taxonomy.
 */
public enum RuleCategory {
    ORDER_DECISION,
    APPROVAL_ERROR,
    MASTER_DATA_ERROR,
    AGENT_POLICY_REJECTION,
    AGENT_CLARIFICATION,
    CONVERSATION_CONFLICT,
    PREVIEW_CONFLICT,
    INFRA_ERROR,
    CATALOG_INCLUSION
}
