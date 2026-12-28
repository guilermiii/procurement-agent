package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@ActiveProfiles("test")
@TestPropertySource(properties = {"procurement.security.jwt.secret=" + TestJwtHelper.TEST_SECRET})
class CatalogAndSupplierLookupIntegrationTest {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;

    @Test
    void lookupEndpointsRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/catalog")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/suppliers")).andExpect(status().isUnauthorized());
    }

    @Test
    void returnsSeededCatalogSortedAndFilterableForAuthenticatedUser() throws Exception {
        String bearer = TestJwtHelper.token("alice", "TI", List.of("EMPLOYEE"));
        String body =
                mockMvc.perform(get("/api/catalog").header("Authorization", "Bearer " + bearer))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(greaterThan(0)))
                        .andExpect(jsonPath("$[0].itemName").isString())
                        .andExpect(jsonPath("$[0].category").isString())
                        .andExpect(jsonPath("$[0].capabilityKey").isString())
                        .andExpect(jsonPath("$[0].billingCycle").isString())
                        .andExpect(jsonPath("$[0].dataClassification").isString())
                        .andExpect(jsonPath("$[0].sanctioned").isBoolean())
                        .andExpect(jsonPath("$[0].availableInternalQuantity").isNumber())
                        .andExpect(jsonPath("$[0].activeQuotesCount").isNumber())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();

        JsonNode items = objectMapper.readTree(body);
        List<String> names = new ArrayList<>();
        items.forEach(n -> names.add(n.get("itemName").asText().toLowerCase(Locale.ROOT)));
        assertThat(names).isSorted();

        mockMvc.perform(
                        get("/api/catalog")
                                .param("q", "notebook")
                                .with(
                                        jwt().jwt(
                                                        j ->
                                                                j.subject("alice")
                                                                        .claim(
                                                                                "department_id",
                                                                                "TI"))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_EMPLOYEE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThan(0))))
                .andExpect(jsonPath("$[0].itemName").isString())
                .andExpect(jsonPath("$[0].referenceUnitPrice").isNumber())
                .andExpect(jsonPath("$[0].expenseType").value("CAPEX"));
    }

    @Test
    void returnsSeededSuppliersWithStatusAndSearchFilters() throws Exception {
        String allBody =
                mockMvc.perform(
                                get("/api/suppliers")
                                        .with(
                                                jwt().jwt(
                                                                j ->
                                                                        j.subject("alice")
                                                                                .claim(
                                                                                        "department_id",
                                                                                        "TI"))
                                                        .authorities(
                                                                new SimpleGrantedAuthority(
                                                                        "ROLE_EMPLOYEE"))))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(greaterThan(0)))
                        .andExpect(jsonPath("$[0].id").isNumber())
                        .andExpect(jsonPath("$[0].name").isString())
                        .andExpect(jsonPath("$[0].status").isString())
                        .andExpect(jsonPath("$[0].infosecCertified").isBoolean())
                        .andExpect(jsonPath("$[0].dpaSigned").isBoolean())
                        .andExpect(jsonPath("$[0].infosecValid").isBoolean())
                        .andExpect(jsonPath("$[0].quotesCount").isNumber())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();

        JsonNode allSuppliers = objectMapper.readTree(allBody);
        List<String> supplierNames = new ArrayList<>();
        allSuppliers.forEach(
                n -> supplierNames.add(n.get("name").asText().toLowerCase(Locale.ROOT)));
        assertThat(supplierNames).isSorted();

        String activeBody =
                mockMvc.perform(
                                get("/api/suppliers")
                                        .param("status", "ACTIVE")
                                        .with(
                                                jwt().jwt(
                                                                j ->
                                                                        j.subject("alice")
                                                                                .claim(
                                                                                        "department_id",
                                                                                        "TI"))
                                                        .authorities(
                                                                new SimpleGrantedAuthority(
                                                                        "ROLE_EMPLOYEE"))))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(greaterThan(0)))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();

        JsonNode activeSuppliers = objectMapper.readTree(activeBody);
        assertThat(activeSuppliers)
                .allSatisfy(n -> assertThat(n.get("status").asText()).isEqualTo("ACTIVE"));

        String firstWord = allSuppliers.get(0).get("name").asText().split("\\s+")[0];
        String searchBody =
                mockMvc.perform(
                                get("/api/suppliers")
                                        .param("q", firstWord.toLowerCase(Locale.ROOT))
                                        .with(
                                                jwt().jwt(
                                                                j ->
                                                                        j.subject("alice")
                                                                                .claim(
                                                                                        "department_id",
                                                                                        "TI"))
                                                        .authorities(
                                                                new SimpleGrantedAuthority(
                                                                        "ROLE_EMPLOYEE"))))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.length()").value(greaterThan(0)))
                        .andReturn()
                        .getResponse()
                        .getContentAsString();

        JsonNode searchedSuppliers = objectMapper.readTree(searchBody);
        assertThat(searchedSuppliers)
                .allSatisfy(
                        n ->
                                assertThat(n.get("name").asText().toLowerCase(Locale.ROOT))
                                        .contains(firstWord.toLowerCase(Locale.ROOT)));
    }
}
