package com.portfolio.procurement.integration;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class CatalogInclusionRequestIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void fullFlowCreateEnforceRbacApprovePreservesThreeQuotesRuleAndReject() throws Exception {
        String employeeBearer =
                "Bearer " + TestJwtHelper.token("alice_req", "TI", List.of("EMPLOYEE"));
        String otherEmployeeBearer =
                "Bearer " + TestJwtHelper.token("bob_other", "TI", List.of("EMPLOYEE"));
        String managerBearer =
                "Bearer " + TestJwtHelper.token("mgr_user", "TI", List.of("IT_MANAGER"));
        String directorBearer =
                "Bearer " + TestJwtHelper.token("dir_user", "TI", List.of("IT_DIRECTOR"));
        String adminBearer = "Bearer " + TestJwtHelper.token("admin_user", "TI", List.of("ADMIN"));

        String uniqueItem = "enterprise-bi-suite-" + UUID.randomUUID().toString().substring(0, 8);
        String rejectedItem = "legacy-tool-" + UUID.randomUUID().toString().substring(0, 8);

        // 401 without JWT
        mockMvc.perform(get("/api/catalog/inclusion-requests"))
                .andExpect(status().isUnauthorized());

        // 404 when referencing nonexistent conversationId
        mockMvc.perform(
                        post("/api/catalog/inclusion-requests")
                                .header("Authorization", employeeBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"itemName\":\""
                                                + uniqueItem
                                                + "\",\"estimatedQuantity\":1,\"justification\":\"sem conversa\",\"conversationId\":\""
                                                + UUID.randomUUID()
                                                + "\"}"))
                .andExpect(status().isNotFound());

        // Employee creates inclusion request (requester/dept derived from JWT)
        String createBody =
                mockMvc.perform(
                                post("/api/catalog/inclusion-requests")
                                        .header("Authorization", employeeBearer)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                "{\"itemName\":\""
                                                        + uniqueItem
                                                        + "\",\"editionOrVersion\":\"2022 Standard\",\"estimatedQuantity\":3,\"justification\":\"Servidor para lab\",\"beneficiaryTeam\":\"engenharia\"}"))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.itemName").value(uniqueItem))
                        .andExpect(jsonPath("$.requesterSub").value("alice_req"))
                        .andExpect(jsonPath("$.department").value("TI"))
                        .andExpect(jsonPath("$.beneficiaryTeam").value("engenharia"))
                        .andExpect(jsonPath("$.status").value("PENDING_TRIAGE"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        long requestId = objectMapper.readTree(createBody).get("id").asLong();

        // Duplicate PENDING_TRIAGE request for same item (case/whitespace-insensitive) returns 409
        mockMvc.perform(
                        post("/api/catalog/inclusion-requests")
                                .header("Authorization", otherEmployeeBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"itemName\":\"  "
                                                + uniqueItem.toUpperCase(java.util.Locale.ROOT)
                                                + "  \",\"estimatedQuantity\":2,\"justification\":\"Duplicata\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.ruleTriggered").value("CATALOG_INCLUSION_ALREADY_PENDING"));

        // User isolation: other employee does NOT see alice's request
        mockMvc.perform(
                        get("/api/catalog/inclusion-requests")
                                .header("Authorization", otherEmployeeBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].itemName", not(hasItem(uniqueItem))));

        // Requester sees own request
        mockMvc.perform(
                        get("/api/catalog/inclusion-requests")
                                .header("Authorization", employeeBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].itemName", hasItem(uniqueItem)));

        // RBAC: EMPLOYEE and IT_MANAGER get 403 on triage
        for (String bearer : List.of(employeeBearer, managerBearer)) {
            mockMvc.perform(
                            post("/api/catalog/inclusion-requests/" + requestId + "/triage")
                                    .header("Authorization", bearer)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            "{\"decision\":\"REJECTED\",\"triageNotes\":\"tentativa\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.status").value(403));
        }

        // Director sees queue and approves -> creates catalog item with 0 active quotes
        String approveBody =
                mockMvc.perform(
                                post("/api/catalog/inclusion-requests/" + requestId + "/triage")
                                        .header("Authorization", directorBearer)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                "{\"decision\":\"APPROVED\",\"triageNotes\":\"Homologado para cotacao\",\"category\":\"SAAS\",\"capabilityKey\":\"os_win_server_"
                                                        + requestId
                                                        + "\",\"billingCycle\":\"ANNUAL\",\"dataClassification\":\"INTERNAL\",\"sanctioned\":true}"))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("APPROVED"))
                        .andExpect(jsonPath("$.decidedBy").value("dir_user"))
                        .andExpect(jsonPath("$.createdCatalogItemId").isNumber())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        JsonNode approveJson = objectMapper.readTree(approveBody);
        long catalogItemId = approveJson.get("createdCatalogItemId").asLong();

        // Double triage returns 409 Conflict
        mockMvc.perform(
                        post("/api/catalog/inclusion-requests/" + requestId + "/triage")
                                .header("Authorization", directorBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"decision\":\"REJECTED\",\"triageNotes\":\"segunda vez\"}"))
                .andExpect(status().isConflict());

        // Attempting to buy newly homologated item without 3 ACTIVE quotes is deterministically
        // REJECTED
        mockMvc.perform(
                        post("/api/orders")
                                .header("Authorization", employeeBearer)
                                .header("Idempotency-Key", "incl-buy-" + UUID.randomUUID())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"itemName\":\""
                                                + uniqueItem
                                                + "\",\"quantity\":1,\"justification\":\"Tentativa sem cotacoes\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.ruleTriggered").exists());

        // Verify catalog item exists with redacted fields for operational user (RN-30)
        mockMvc.perform(
                        get("/api/catalog")
                                .param("q", uniqueItem)
                                .header("Authorization", employeeBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(catalogItemId))
                .andExpect(jsonPath("$[0].activeQuotesCount").doesNotExist())
                .andExpect(jsonPath("$[0].referenceUnitPrice").doesNotExist());

        // Privileged role sees exact 0 activeQuotesCount
        mockMvc.perform(
                        get("/api/catalog")
                                .param("q", uniqueItem)
                                .header("Authorization", directorBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(catalogItemId))
                .andExpect(jsonPath("$[0].activeQuotesCount").value(0));

        // Reject flow
        String rejectCreateBody =
                mockMvc.perform(
                                post("/api/catalog/inclusion-requests")
                                        .header("Authorization", employeeBearer)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                "{\"itemName\":\""
                                                        + rejectedItem
                                                        + "\",\"estimatedQuantity\":1,\"justification\":\"Legado\"}"))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        long rejectId = objectMapper.readTree(rejectCreateBody).get("id").asLong();

        mockMvc.perform(
                        post("/api/catalog/inclusion-requests/" + rejectId + "/triage")
                                .header("Authorization", adminBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"decision\":\"REJECTED\",\"triageNotes\":\"Fora de escopo\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.decidedBy").value("admin_user"))
                .andExpect(jsonPath("$.createdCatalogItemId").doesNotExist());

        // After REJECTED, a new PENDING_TRIAGE request for the same item is allowed
        mockMvc.perform(
                        post("/api/catalog/inclusion-requests")
                                .header("Authorization", employeeBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"itemName\":\""
                                                + rejectedItem
                                                + "\",\"estimatedQuantity\":1,\"justification\":\"Nova tentativa\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING_TRIAGE"));

        // Audit logs contain requested, approved and rejected events
        mockMvc.perform(get("/api/audit").header("Authorization", directorBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].ruleTriggered", hasItem("CATALOG_INCLUSION_REQUESTED")))
                .andExpect(jsonPath("$[*].ruleTriggered", hasItem("CATALOG_INCLUSION_APPROVED")))
                .andExpect(jsonPath("$[*].ruleTriggered", hasItem("CATALOG_INCLUSION_REJECTED")));
    }
}
