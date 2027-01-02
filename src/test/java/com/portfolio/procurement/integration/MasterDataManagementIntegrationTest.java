package com.portfolio.procurement.integration;

import static org.hamcrest.Matchers.greaterThan;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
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
class MasterDataManagementIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void enforcesRbacAcrossSupplierCatalogAndQuoteMutations() throws Exception {
        String employeeBearer = "Bearer " + TestJwtHelper.token("emp", "TI", List.of("EMPLOYEE"));
        String coordBearer =
                "Bearer " + TestJwtHelper.token("coord", "TI", List.of("IT_COORDINATOR"));
        String managerBearer = "Bearer " + TestJwtHelper.token("mgr", "TI", List.of("IT_MANAGER"));

        // 401 without JWT across all mutation endpoints
        mockMvc.perform(
                        post("/api/suppliers")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"name\":\"NoAuth\",\"status\":\"ACTIVE\",\"infosecCertified\":true,\"dpaSigned\":true}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401));
        mockMvc.perform(
                        patch("/api/suppliers/1")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"status\":\"BLOCKED\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(
                        post("/api/catalog")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"itemName\":\"NoAuthItem\",\"category\":\"SAAS\",\"capabilityKey\":\"k\",\"billingCycle\":\"MONTHLY\",\"dataClassification\":\"INTERNAL\",\"sanctioned\":true}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(
                        post("/api/suppliers/1/quotes")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        "{\"catalogItemId\":1,\"unitPrice\":100.00,\"deliveryDays\":5}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(
                        patch("/api/suppliers/1/quotes/1")
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"unitPrice\":99.00,\"deliveryDays\":2}"))
                .andExpect(status().isUnauthorized());

        // 403 ProblemDetail for ROLE_EMPLOYEE, ROLE_IT_COORDINATOR and ROLE_IT_MANAGER
        for (String bearer : List.of(employeeBearer, coordBearer, managerBearer)) {
            mockMvc.perform(
                            post("/api/suppliers")
                                    .header("Authorization", bearer)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            "{\"name\":\"Blocked\",\"status\":\"ACTIVE\",\"infosecCertified\":true,\"dpaSigned\":true}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.status").value(403));

            mockMvc.perform(
                            patch("/api/suppliers/1")
                                    .header("Authorization", bearer)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"status\":\"BLOCKED\"}"))
                    .andExpect(status().isForbidden());

            mockMvc.perform(
                            post("/api/catalog")
                                    .header("Authorization", bearer)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            "{\"itemName\":\"BlockedItem\",\"category\":\"SAAS\",\"capabilityKey\":\"k\",\"billingCycle\":\"MONTHLY\",\"dataClassification\":\"INTERNAL\",\"sanctioned\":true}"))
                    .andExpect(status().isForbidden());

            mockMvc.perform(
                            post("/api/suppliers/1/quotes")
                                    .header("Authorization", bearer)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content(
                                            "{\"catalogItemId\":1,\"unitPrice\":100.00,\"deliveryDays\":5}"))
                    .andExpect(status().isForbidden());

            mockMvc.perform(
                            patch("/api/suppliers/1/quotes/1")
                                    .header("Authorization", bearer)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"unitPrice\":99.00,\"deliveryDays\":2}"))
                    .andExpect(status().isForbidden());

            mockMvc.perform(
                            post("/api/catalog/inclusion-requests/1/triage")
                                    .header("Authorization", bearer)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"decision\":\"REJECTED\",\"note\":\"blocked\"}"))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void supportsFullSupplierCatalogAndQuoteLifecycleForDirectorAndAdmin() throws Exception {
        String directorBearer =
                "Bearer " + TestJwtHelper.token("diretor", "TI", List.of("IT_DIRECTOR"));
        String adminBearer = "Bearer " + TestJwtHelper.token("admin", "TI", List.of("ADMIN"));
        String employeeBearer = "Bearer " + TestJwtHelper.token("emp", "TI", List.of("EMPLOYEE"));

        String uniqueSuffix = UUID.randomUUID().toString().substring(0, 8);
        String supplierName = "Fornecedor E2E " + uniqueSuffix;
        String itemName = "SaaS E2E " + uniqueSuffix;

        // Create supplier as IT_DIRECTOR
        String supplierBody =
                mockMvc.perform(
                                post("/api/suppliers")
                                        .header("Authorization", directorBearer)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                """
                                                {
                                                  "name": "%s",
                                                  "status": "ACTIVE",
                                                  "infosecCertified": true,
                                                  "infosecExpiresAt": "2028-12-31",
                                                  "dpaSigned": false
                                                }
                                                """
                                                        .formatted(supplierName)))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.name").value(supplierName))
                        .andExpect(jsonPath("$.infosecValid").value(true))
                        .andExpect(jsonPath("$.dpaSigned").value(false))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        long supplierId = objectMapper.readTree(supplierBody).get("id").asLong();

        // Duplicate supplier returns 409
        mockMvc.perform(
                        post("/api/suppliers")
                                .header("Authorization", adminBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {
                                          "name": "%s",
                                          "status": "ACTIVE",
                                          "infosecCertified": true,
                                          "dpaSigned": true
                                        }
                                        """
                                                .formatted(supplierName.toLowerCase())))
                .andExpect(status().isConflict());

        // Warm catalog snapshot before creating a new item
        mockMvc.perform(get("/api/catalog").header("Authorization", employeeBearer))
                .andExpect(status().isOk());

        // Create catalog item as ADMIN
        String catalogBody =
                mockMvc.perform(
                                post("/api/catalog")
                                        .header("Authorization", adminBearer)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                """
                                                {
                                                  "itemName": "%s",
                                                  "category": "SAAS",
                                                  "capabilityKey": "cap-%s",
                                                  "billingCycle": "MONTHLY",
                                                  "dataClassification": "RESTRICTED_PII",
                                                  "sanctioned": true
                                                }
                                                """
                                                        .formatted(itemName, uniqueSuffix)))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.itemName").value(itemName))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        long catalogItemId = objectMapper.readTree(catalogBody).get("id").asLong();

        // Newly committed catalog item is visible in catalog search (redacted for employee, full
        // for director)
        mockMvc.perform(
                        get("/api/catalog")
                                .param("q", itemName)
                                .header("Authorization", employeeBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(catalogItemId))
                .andExpect(jsonPath("$[0].activeQuotesCount").doesNotExist());

        mockMvc.perform(
                        get("/api/catalog")
                                .param("q", itemName)
                                .header("Authorization", directorBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(catalogItemId))
                .andExpect(jsonPath("$[0].activeQuotesCount").value(0));

        // Duplicate catalog item returns 409
        mockMvc.perform(
                        post("/api/catalog")
                                .header("Authorization", adminBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {
                                          "itemName": "  %s  ",
                                          "category": "SAAS",
                                          "capabilityKey": "cap-%s",
                                          "billingCycle": "MONTHLY",
                                          "dataClassification": "RESTRICTED_PII",
                                          "sanctioned": true
                                        }
                                        """
                                                .formatted(itemName.toLowerCase(), uniqueSuffix)))
                .andExpect(status().isConflict());

        // Invalid quote price returns 400
        mockMvc.perform(
                        post("/api/suppliers/" + supplierId + "/quotes")
                                .header("Authorization", adminBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {
                                          "catalogItemId": %d,
                                          "unitPrice": 0,
                                          "deliveryDays": -1
                                        }
                                        """
                                                .formatted(catalogItemId)))
                .andExpect(status().isBadRequest());

        // Missing resources return 404
        mockMvc.perform(
                        patch("/api/suppliers/999999")
                                .header("Authorization", adminBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"status\":\"BLOCKED\"}"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/suppliers/999999/quotes").header("Authorization", employeeBearer))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/suppliers/999999/quotes").header("Authorization", directorBearer))
                .andExpect(status().isNotFound());
        mockMvc.perform(
                        patch("/api/suppliers/" + supplierId + "/quotes/999999")
                                .header("Authorization", adminBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"unitPrice\":10.00,\"deliveryDays\":1}"))
                .andExpect(status().isNotFound());

        // Create quote: monthly 250 -> annual TCV 3000; DPA false + RESTRICTED_PII ->
        // infosecEligible false
        String quoteBody =
                mockMvc.perform(
                                post("/api/suppliers/" + supplierId + "/quotes")
                                        .header("Authorization", directorBearer)
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                """
                                                {
                                                  "catalogItemId": %d,
                                                  "unitPrice": 250.00,
                                                  "deliveryDays": 5
                                                }
                                                """
                                                        .formatted(catalogItemId)))
                        .andExpect(status().isCreated())
                        .andExpect(jsonPath("$.annualTcv").value(3000.0))
                        .andExpect(jsonPath("$.infosecEligible").value(false))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        long quoteId = objectMapper.readTree(quoteBody).get("id").asLong();

        // Duplicate quote returns 409
        mockMvc.perform(
                        post("/api/suppliers/" + supplierId + "/quotes")
                                .header("Authorization", directorBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {
                                          "catalogItemId": %d,
                                          "unitPrice": 200.00,
                                          "deliveryDays": 3
                                        }
                                        """
                                                .formatted(catalogItemId)))
                .andExpect(status().isConflict());

        // Update supplier DPA signed -> true
        mockMvc.perform(
                        patch("/api/suppliers/" + supplierId)
                                .header("Authorization", directorBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"dpaSigned\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dpaSigned").value(true));

        // Update quote price -> monthly 400 -> annual TCV 4800 and now infosecEligible true
        mockMvc.perform(
                        patch("/api/suppliers/" + supplierId + "/quotes/" + quoteId)
                                .header("Authorization", adminBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"unitPrice\":400.00,\"deliveryDays\":2}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.annualTcv").value(4800.0))
                .andExpect(jsonPath("$.deliveryDays").value(2))
                .andExpect(jsonPath("$.infosecEligible").value(true));

        // Catalog lookup must immediately reflect live quote price for privileged role
        mockMvc.perform(
                        get("/api/catalog")
                                .param("q", itemName)
                                .header("Authorization", directorBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].referenceUnitPrice").value(400.0))
                .andExpect(jsonPath("$[0].activeQuotesCount").value(1));

        // Clear InfoSec expiration date explicitly -> infosecValid false and quote infosecEligible
        // false
        mockMvc.perform(
                        patch("/api/suppliers/" + supplierId)
                                .header("Authorization", directorBearer)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"clearInfosecExpiresAt\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.infosecExpiresAt").doesNotExist())
                .andExpect(jsonPath("$.infosecValid").value(false));

        // Catalog lookup must immediately drop non-compliant quote reference price
        mockMvc.perform(
                        get("/api/catalog")
                                .param("q", itemName)
                                .header("Authorization", directorBearer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].referenceUnitPrice").doesNotExist())
                .andExpect(jsonPath("$[0].activeQuotesCount").value(1));

        // Employee receives 403 on supplier quotes (RN-28); privileged role reads quotes
        mockMvc.perform(
                        get("/api/suppliers/" + supplierId + "/quotes")
                                .header("Authorization", employeeBearer))
                .andExpect(status().isForbidden());

        String listBody =
                mockMvc.perform(
                                get("/api/suppliers/" + supplierId + "/quotes")
                                        .header("Authorization", directorBearer))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(greaterThan(0)))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        JsonNode listed = objectMapper.readTree(listBody);
        org.assertj.core.api.Assertions.assertThat(listed.get(0).get("annualTcv").decimalValue())
                .isEqualByComparingTo("4800.00");
        org.assertj.core.api.Assertions.assertThat(listed.get(0).get("infosecEligible").asBoolean())
                .isFalse();
    }
}
