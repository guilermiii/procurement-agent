package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.portfolio.procurement.agent.CostTracker;
import com.portfolio.procurement.service.BudgetHoldExpirationJob;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class ObservabilityIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @Autowired private MeterRegistry meterRegistry;

    @Autowired private CostTracker costTracker;

    @Autowired private BudgetHoldExpirationJob budgetHoldExpirationJob;

    @Test
    void healthProbesArePublicAndUp() throws Exception {
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/actuator/health/liveness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));

        mockMvc.perform(get("/actuator/health/readiness"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void prometheusAndInfoRequireOpsOrAdminRole() throws Exception {
        mockMvc.perform(get("/actuator/prometheus")).andExpect(status().isUnauthorized());

        mockMvc.perform(
                        get("/actuator/prometheus")
                                .with(
                                        jwt().authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_EMPLOYEE"))))
                .andExpect(status().isForbidden());

        mockMvc.perform(
                        get("/actuator/info")
                                .with(
                                        jwt().authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_EMPLOYEE"))))
                .andExpect(status().isForbidden());

        mockMvc.perform(
                        get("/actuator/prometheus")
                                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_OPS"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("jvm_")));

        mockMvc.perform(
                        get("/actuator/info")
                                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_ADMIN"))))
                .andExpect(status().isOk());
    }

    @Test
    void recordsProcurementMetricsForOrdersTokensAndCost() throws Exception {
        String key = "obs-order-" + UUID.randomUUID();
        String body =
                """
                {
                  "requester": "obs-user",
                  "department": "TI",
                  "itemName": "notebook",
                  "quantity": 1
                }
                """;

        double beforeOrders = counterValue("procurement.orders.created");
        double beforePromptTokens = counterValue("procurement.agent.llm.tokens", "type", "prompt");

        mockMvc.perform(
                        post("/api/orders")
                                .header("Idempotency-Key", key)
                                .with(
                                        jwt().jwt(
                                                        j ->
                                                                j.subject("obs-user")
                                                                        .claim(
                                                                                "department_id",
                                                                                "TI"))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_EMPLOYEE")))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isCreated());

        costTracker.estimateAndRecordCostUsd(500, 100);
        budgetHoldExpirationJob.expireDueHolds();

        assertThat(counterValue("procurement.orders.created")).isGreaterThan(beforeOrders);
        assertThat(counterValue("procurement.agent.llm.tokens", "type", "prompt"))
                .isEqualTo(beforePromptTokens + 500.0);

        mockMvc.perform(
                        get("/actuator/prometheus")
                                .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_OPS"))))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("procurement_orders_total")))
                .andExpect(content().string(containsString("procurement_agent_llm_tokens_total")))
                .andExpect(
                        content().string(containsString("procurement_agent_llm_cost_usd_total")));
    }

    private double counterValue(String name, String... tags) {
        return meterRegistry.find(name).tags(tags).counters().stream()
                .mapToDouble(Counter::count)
                .sum();
    }
}
