package com.portfolio.procurement.integration;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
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
class SecurityJwtIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;

    @Test
    void returns401ProblemDetailWithoutToken() throws Exception {
        mockMvc.perform(get("/api/orders"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.title").value("Unauthorized"));
    }

    @Test
    void returns401ProblemDetailWithExpiredToken() throws Exception {
        String expired = TestJwtHelper.expiredToken("alice", "TI", List.of("EMPLOYEE"));

        mockMvc.perform(get("/api/orders").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void returns403ProblemDetailWhenEmployeeTriesToApprove() throws Exception {
        mockMvc.perform(
                        post("/api/approvals/1/decision")
                                .with(
                                        jwt().jwt(
                                                        j ->
                                                                j.subject("bob")
                                                                        .claim(
                                                                                "department_id",
                                                                                "TI"))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_EMPLOYEE")))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"approved\":true,\"reason\":\"tentativa\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.title").value("Forbidden"));
    }

    @Test
    void derivesRequesterAndDepartmentFromJwtAndEnforcesSodUsingJwtSubject() throws Exception {
        String key = "jwt-sod-" + UUID.randomUUID();
        String body =
                """
                {
                  "requester": "spoofed-user",
                  "department": "FINANCEIRO",
                  "itemName": "notebook",
                  "quantity": 1
                }
                """;

        String responseBody =
                mockMvc.perform(
                                post("/api/orders")
                                        .header("Idempotency-Key", key)
                                        .with(
                                                jwt().jwt(
                                                                j ->
                                                                        j.subject("alice")
                                                                                .claim(
                                                                                        "department_id",
                                                                                        "TI"))
                                                        .authorities(
                                                                new SimpleGrantedAuthority(
                                                                        "ROLE_EMPLOYEE")))
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(body))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.requester").value("alice"))
                        .andExpect(jsonPath("$.department").value("TI"))
                        .andExpect(jsonPath("$.status").value("PENDING_APPROVAL"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();

        com.fasterxml.jackson.databind.JsonNode json =
                new com.fasterxml.jackson.databind.ObjectMapper().readTree(responseBody);
        long orderId = json.get("id").asLong();

        // Alice (same sub as requester) tries to approve while spoofing approver in JSON
        mockMvc.perform(
                        post("/api/approvals/" + orderId + "/decision")
                                .with(
                                        jwt().jwt(
                                                        j ->
                                                                j.subject("alice")
                                                                        .claim(
                                                                                "department_id",
                                                                                "TI"))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_IT_DIRECTOR")))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"approver\":\"other\",\"approverRole\":\"IT_DIRECTOR\",\"approved\":true,\"reason\":\"self\"}"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    void acceptsOrderPayloadOmittingRequesterAndDepartmentWhenBoundFromJwt() throws Exception {
        String key = "jwt-omit-" + UUID.randomUUID();
        String body =
                """
                {
                  "itemName": "mouse sem fio",
                  "quantity": 1
                }
                """;

        mockMvc.perform(
                        post("/api/orders")
                                .header("Idempotency-Key", key)
                                .with(
                                        jwt().jwt(
                                                        j ->
                                                                j.subject("bob-jwt")
                                                                        .claim(
                                                                                "department_id",
                                                                                "TI"))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_EMPLOYEE")))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.requester").value("bob-jwt"))
                .andExpect(jsonPath("$.department").value("TI"))
                .andExpect(jsonPath("$.status").value("APPROVED"));
    }

    @Test
    void authMeResolvesCoordinatorAsPrimaryRoleEvenWithAdminRole() throws Exception {
        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        "/api/auth/me")
                                .with(
                                        jwt().jwt(
                                                        j ->
                                                                j.subject("coord-1")
                                                                        .claim(
                                                                                "department_id",
                                                                                "TI"))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_IT_COORDINATOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryRole").value("IT_COORDINATOR"));

        mockMvc.perform(
                        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                                        "/api/auth/me")
                                .with(
                                        jwt().jwt(
                                                        j ->
                                                                j.subject("coord-admin")
                                                                        .claim(
                                                                                "department_id",
                                                                                "TI"))
                                                .authorities(
                                                        new SimpleGrantedAuthority("ROLE_ADMIN"),
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_IT_COORDINATOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.primaryRole").value("IT_COORDINATOR"));
    }
}
