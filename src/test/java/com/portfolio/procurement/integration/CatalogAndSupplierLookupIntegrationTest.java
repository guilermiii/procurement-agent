package com.portfolio.procurement.integration;

import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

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

    @Test
    void lookupEndpointsRequireAuthentication() throws Exception {
        mockMvc.perform(get("/api/catalog")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/suppliers")).andExpect(status().isUnauthorized());
    }

    @Test
    void returnsSeededCatalogSortedAndFilterableForAuthenticatedUser() throws Exception {
        mockMvc.perform(
                        get("/api/catalog")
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
                .andExpect(jsonPath("$[0].itemName").isString())
                .andExpect(jsonPath("$[0].category").isString())
                .andExpect(jsonPath("$[0].capabilityKey").isString())
                .andExpect(jsonPath("$[0].billingCycle").isString())
                .andExpect(jsonPath("$[0].dataClassification").isString())
                .andExpect(jsonPath("$[0].sanctioned").isBoolean())
                .andExpect(jsonPath("$[0].availableInternalQuantity").isNumber())
                .andExpect(jsonPath("$[0].activeQuotesCount").isNumber());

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
                .andExpect(jsonPath("$[0].quotesCount").isNumber());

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
                .andExpect(jsonPath("$[0].status").value("ACTIVE"));
    }
}
