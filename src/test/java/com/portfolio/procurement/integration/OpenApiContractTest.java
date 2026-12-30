package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Iterator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class OpenApiContractTest extends AbstractPostgresIntegrationTest {

    private static final String EXPECTED_CSP =
            "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; font-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void apiDocsRequiresJwtAuthentication() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
    }

    @Test
    void authenticatedApiDocsExposesAll29OperationsAndBearerScheme() throws Exception {
        String json =
                mockMvc.perform(
                                get("/v3/api-docs")
                                        .with(
                                                jwt().jwt(
                                                                j ->
                                                                        j.subject("doc-reader")
                                                                                .claim(
                                                                                        "department_id",
                                                                                        "TI"))
                                                        .authorities(
                                                                new SimpleGrantedAuthority(
                                                                        "ROLE_EMPLOYEE"))))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.openapi").exists())
                        .andExpect(jsonPath("$.info.title").value("IT Procurement Agent API"))
                        .andExpect(
                                jsonPath("$.components.securitySchemes.bearerAuth.type")
                                        .value("http"))
                        .andExpect(
                                jsonPath("$.components.securitySchemes.bearerAuth.scheme")
                                        .value("bearer"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();

        JsonNode root = objectMapper.readTree(json);
        JsonNode paths = root.path("paths");
        int operationCount = 0;
        Iterator<JsonNode> pathNodes = paths.elements();
        while (pathNodes.hasNext()) {
            JsonNode pathItem = pathNodes.next();
            operationCount += pathItem.size();
        }
        assertThat(operationCount).isEqualTo(29);
        assertThat(paths.has("/api/auth/providers")).isTrue();
        assertThat(paths.has("/api/auth/me")).isTrue();
        assertThat(paths.has("/api/auth/logout")).isTrue();
        assertThat(paths.has("/api/orders")).isTrue();
        assertThat(paths.has("/api/agent/orders/stream")).isTrue();
        assertThat(paths.has("/api/agent/orders/confirm")).isTrue();
        assertThat(paths.has("/api/approvals/{orderId}/decision")).isTrue();
        assertThat(paths.has("/api/catalog/inclusion-requests/{id}/triage")).isTrue();
    }

    @Test
    void strictCspHeaderIsPreservedAndSwaggerUiIsAbsent() throws Exception {
        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", EXPECTED_CSP));

        mockMvc.perform(
                        get("/swagger-ui/index.html")
                                .with(
                                        jwt().jwt(
                                                        j ->
                                                                j.subject("doc-reader")
                                                                        .claim(
                                                                                "department_id",
                                                                                "TI"))))
                .andExpect(status().isNotFound());
    }
}
