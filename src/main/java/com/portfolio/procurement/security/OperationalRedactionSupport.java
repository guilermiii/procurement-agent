package com.portfolio.procurement.security;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.portfolio.procurement.rules.RuleCode;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Redacts management-only details (internal inventory source references, competing supplier quotes,
 * budget summaries, and catalog pricing/stock fields) for non-privileged operational responses.
 */
public final class OperationalRedactionSupport {

    private static final Logger log = LoggerFactory.getLogger(OperationalRedactionSupport.class);
    private static final String SOURCES_MARKER = " Fontes:";
    private static final String REDACTED_SUBOPTIMAL_QUOTE_MSG =
            "Existe cotacao elegivel mais vantajosa no catalogo.";

    private OperationalRedactionSupport() {}

    public static boolean isBudgetQuickReply(String label, String message) {
        String l = label != null ? label.toLowerCase(Locale.ROOT) : "";
        String m = message != null ? message.toLowerCase(Locale.ROOT) : "";
        return l.contains("orçamento")
                || l.contains("orcamento")
                || m.contains("orçamento")
                || m.contains("orcamento");
    }

    public static String extractRuleTriggered(String rawJson, ObjectMapper objectMapper) {
        if (rawJson == null || rawJson.isBlank() || objectMapper == null) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            JsonNode ruleNode = root != null ? root.get("ruleTriggered") : null;
            return ruleNode != null && ruleNode.isTextual() ? ruleNode.asText() : null;
        } catch (JsonProcessingException ex) {
            return null;
        }
    }

    public static String redactRejectionReason(String ruleTriggered, String reason) {
        if (reason == null || reason.isBlank()) {
            return reason;
        }
        if (RuleCode.INTERNAL_STOCK_OR_LICENSE_AVAILABLE.code().equals(ruleTriggered)) {
            int idx = reason.indexOf(SOURCES_MARKER);
            if (idx >= 0) {
                return reason.substring(0, idx).trim();
            }
            return reason;
        }
        if (RuleCode.SUBOPTIMAL_QUOTE_SELECTED.code().equals(ruleTriggered)) {
            return REDACTED_SUBOPTIMAL_QUOTE_MSG;
        }
        return reason;
    }

    public static String redactStructuredPayloadJson(String rawJson, ObjectMapper objectMapper) {
        if (rawJson == null || rawJson.isBlank() || objectMapper == null) {
            return rawJson;
        }
        try {
            JsonNode root = objectMapper.readTree(rawJson);
            if (!(root instanceof ObjectNode obj)) {
                return rawJson;
            }
            boolean mutated = false;
            if (obj.has("budgetSummaries")) {
                obj.remove("budgetSummaries");
                mutated = true;
            }
            if (obj.get("quickReplies") instanceof ArrayNode replies) {
                ArrayNode filtered = objectMapper.createArrayNode();
                boolean dropped = false;
                for (JsonNode qr : replies) {
                    String label = qr.hasNonNull("label") ? qr.get("label").asText() : "";
                    String message = qr.hasNonNull("message") ? qr.get("message").asText() : "";
                    if (isBudgetQuickReply(label, message)) {
                        dropped = true;
                    } else {
                        filtered.add(qr);
                    }
                }
                if (dropped) {
                    obj.set("quickReplies", filtered);
                    mutated = true;
                }
            }
            if (obj.get("catalogOptions") instanceof ArrayNode options) {
                for (JsonNode node : options) {
                    if (node instanceof ObjectNode itemObj) {
                        itemObj.putNull("referenceUnitPrice");
                        itemObj.putNull("expenseType");
                        itemObj.putNull("availableInternalQuantity");
                        itemObj.putNull("activeQuotesCount");
                        mutated = true;
                    }
                }
            }
            return mutated ? objectMapper.writeValueAsString(obj) : rawJson;
        } catch (JsonProcessingException ex) {
            log.warn("Failed to parse structuredPayload during operational redaction; omitting");
            return null;
        }
    }
}
