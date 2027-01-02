package com.portfolio.procurement.rules;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.procurement.agent.AgentStepStreamService;
import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.security.AgentRateLimitFilter;
import com.portfolio.procurement.service.CatalogInclusionRequestService;
import com.portfolio.procurement.service.ConversationService;
import com.portfolio.procurement.service.OrderService;
import com.portfolio.procurement.service.UpstreamAiFailureSupport;
import java.util.Arrays;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class RuleCodeTest {

    private static final Pattern RULE_ID_PATTERN = Pattern.compile("^RN-\\d{2}(\\.\\d+)?$");

    @Test
    void allRuleCodesShouldHaveUniqueCodeValidRuleIdAndNonBlankMetadata() {
        Set<String> uniqueCodes =
                Arrays.stream(RuleCode.values()).map(RuleCode::code).collect(Collectors.toSet());

        assertThat(uniqueCodes).hasSize(RuleCode.values().length);
        assertThat(RuleCode.values()).hasSize(56);

        for (RuleCode ruleCode : RuleCode.values()) {
            assertThat(ruleCode.code()).isEqualTo(ruleCode.name());
            assertThat(ruleCode.ruleId()).matches(RULE_ID_PATTERN);
            assertThat(ruleCode.category()).isNotNull();
            assertThat(ruleCode.httpStatuses()).isNotNull();
            assertThat(ruleCode.emissionContext()).isNotBlank();
            assertThat(ruleCode.description()).isNotBlank();
        }
    }

    @Test
    void agentReportableRuleCodesShouldMatchProcurementToolsAllowlistExactly() {
        Set<String> fromEnum =
                Arrays.stream(RuleCode.values())
                        .filter(RuleCode::agentReportable)
                        .map(RuleCode::code)
                        .collect(Collectors.toSet());

        assertThat(fromEnum).isEqualTo(ProcurementTools.ALLOWED_POLICY_REJECTION_RULES);
        assertThat(fromEnum).hasSize(9);
        assertThat(fromEnum).doesNotContain("APPROVED", "PENDING_APPROVAL", "GATEWAY_TIMEOUT");
    }

    @Test
    void ruleCodeEnumShouldStayAlignedWithExistingServiceConstants() {
        assertThat(RuleCode.BUDGET_HOLD_EXPIRED.code())
                .isEqualTo(OrderService.RULE_BUDGET_HOLD_EXPIRED);
        assertThat(RuleCode.CATALOG_ITEM_NOT_FOUND.code())
                .isEqualTo(OrderService.RULE_CATALOG_ITEM_NOT_FOUND);
        assertThat(RuleCode.CONVERSATION_EXPIRED.code())
                .isEqualTo(ConversationService.RULE_CONVERSATION_EXPIRED);
        assertThat(RuleCode.CONVERSATION_TURN_IN_PROGRESS.code())
                .isEqualTo(ConversationService.RULE_CONVERSATION_TURN_IN_PROGRESS);
        assertThat(RuleCode.LLM_TIMEOUT.code())
                .isEqualTo(UpstreamAiFailureSupport.RULE_LLM_TIMEOUT);
        assertThat(RuleCode.LLM_UNAVAILABLE.code())
                .isEqualTo(UpstreamAiFailureSupport.RULE_LLM_UNAVAILABLE);
        assertThat(RuleCode.STREAM_CAPACITY_EXCEEDED.code())
                .isEqualTo(AgentStepStreamService.RULE_STREAM_CAPACITY_EXCEEDED);
        assertThat(RuleCode.RATE_LIMIT_EXCEEDED.code())
                .isEqualTo(AgentRateLimitFilter.RULE_RATE_LIMIT_EXCEEDED);
        assertThat(RuleCode.CATALOG_INCLUSION_REQUESTED.code())
                .isEqualTo(CatalogInclusionRequestService.RULE_CATALOG_INCLUSION_REQUESTED);
        assertThat(RuleCode.CATALOG_INCLUSION_APPROVED.code())
                .isEqualTo(CatalogInclusionRequestService.RULE_CATALOG_INCLUSION_APPROVED);
        assertThat(RuleCode.CATALOG_INCLUSION_REJECTED.code())
                .isEqualTo(CatalogInclusionRequestService.RULE_CATALOG_INCLUSION_REJECTED);
        assertThat(RuleCode.CATALOG_ITEM_ALREADY_EXISTS.code())
                .isEqualTo(CatalogInclusionRequestService.RULE_CATALOG_ITEM_ALREADY_EXISTS);
        assertThat(RuleCode.CATALOG_INCLUSION_ALREADY_PENDING.code())
                .isEqualTo(CatalogInclusionRequestService.RULE_CATALOG_INCLUSION_ALREADY_PENDING);
        assertThat(RuleCode.INVALID_TRIAGE_DECISION.code())
                .isEqualTo(CatalogInclusionRequestService.RULE_INVALID_TRIAGE_DECISION);
        assertThat(RuleCode.INVALID_HOMOLOGATION_DATA.code())
                .isEqualTo(CatalogInclusionRequestService.RULE_INVALID_HOMOLOGATION_DATA);
    }

    @Test
    void gatewayTimeoutLabelMustNotBeModeledAsRuleCode() {
        Set<String> codes =
                Arrays.stream(RuleCode.values()).map(RuleCode::code).collect(Collectors.toSet());
        assertThat(codes).doesNotContain("GATEWAY_TIMEOUT", "APPROVAL_DENIED", "AGENT_TELEMETRY");
    }
}
