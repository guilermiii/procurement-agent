package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.service.CatalogLookupService;
import com.portfolio.procurement.service.IdempotencyService;
import com.portfolio.procurement.service.OrderService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class CatalogAndSupplierLookupIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private CatalogLookupService catalogLookupService;
    @Autowired private OrderService orderService;
    @Autowired private IdempotencyService idempotencyService;
    @Autowired private PurchaseOrderRepository orderRepository;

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
                        .andExpect(jsonPath("$[0].availableInternalQuantity").doesNotExist())
                        .andExpect(jsonPath("$[0].activeQuotesCount").doesNotExist())
                        .andExpect(jsonPath("$[0].referenceUnitPrice").doesNotExist())
                        .andExpect(jsonPath("$[0].expenseType").doesNotExist())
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
                                                                j.subject("coord")
                                                                        .claim(
                                                                                "department_id",
                                                                                "TI"))
                                                .authorities(
                                                        new SimpleGrantedAuthority(
                                                                "ROLE_IT_COORDINATOR"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(greaterThan(0))))
                .andExpect(jsonPath("$[0].itemName").isString())
                .andExpect(jsonPath("$[0].referenceUnitPrice").isNumber())
                .andExpect(jsonPath("$[0].expenseType").value("CAPEX"));
    }

    @Test
    void returnsSeededSuppliersWithStatusAndSearchFilters() throws Exception {
        // Operational user receives 403 on GET /api/suppliers (RN-28)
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
                .andExpect(status().isForbidden());

        String allBody =
                mockMvc.perform(
                                get("/api/suppliers")
                                        .with(
                                                jwt().jwt(
                                                                j ->
                                                                        j.subject("coord")
                                                                                .claim(
                                                                                        "department_id",
                                                                                        "TI"))
                                                        .authorities(
                                                                new SimpleGrantedAuthority(
                                                                        "ROLE_IT_COORDINATOR"))))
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
                                                                        j.subject("coord")
                                                                                .claim(
                                                                                        "department_id",
                                                                                        "TI"))
                                                        .authorities(
                                                                new SimpleGrantedAuthority(
                                                                        "ROLE_IT_COORDINATOR"))))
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
                                                                        j.subject("coord")
                                                                                .claim(
                                                                                        "department_id",
                                                                                        "TI"))
                                                        .authorities(
                                                                new SimpleGrantedAuthority(
                                                                        "ROLE_IT_COORDINATOR"))))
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

    @Test
    void flexibleCatalogSearchResolvesMonitoresAndMissingWindowsServerWithoutError() {
        List<CatalogLookupResponse> monitors =
                catalogLookupService.searchCatalogFlexible("monitores", 5);
        assertThat(monitors)
                .extracting(CatalogLookupResponse::itemName)
                .contains("monitor 27 polegadas");

        List<CatalogLookupResponse> missing =
                catalogLookupService.searchCatalogFlexible("licencas de windows-server", 5);
        assertThat(missing).isEmpty();

        List<CatalogLookupResponse> allCatalog = catalogLookupService.listCatalog(null);
        assertThat(allCatalog.size()).isGreaterThan(5);
        List<String> allNames =
                allCatalog.stream().map(c -> c.itemName().toLowerCase(Locale.ROOT)).toList();
        assertThat(allNames).isSorted();
    }

    @Test
    void directOrderApiKeeps404ForMissingItemWhileAgentPathRejectsAndIsolatesMyOrders()
            throws Exception {
        String bearerAlice = TestJwtHelper.token("alice-s1", "TI", List.of("EMPLOYEE"));
        String restKey = "rest-missing-" + UUID.randomUUID();

        mockMvc.perform(
                        post("/api/orders")
                                .header("Authorization", "Bearer " + bearerAlice)
                                .header("Idempotency-Key", restKey)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(
                                        """
                                        {
                                          "itemName": "windows-server",
                                          "quantity": 1
                                        }
                                        """))
                .andExpect(status().isNotFound());

        String agentKey = "agent-missing-" + UUID.randomUUID();
        CreateOrderRequest agentReq =
                new CreateOrderRequest(
                        "alice-s1",
                        "TI",
                        "windows-server",
                        2,
                        null,
                        null,
                        "teste slice 1",
                        0,
                        0,
                        null);
        String agentHash = idempotencyService.computeAgentHash("alice-s1", "TI", "windows-server");
        OrderService.CreateOrderResult agentResult =
                orderService.createOrderForAgent(agentKey, agentReq, agentHash);

        assertThat(agentResult.order().getStatus()).isEqualTo(OrderStatus.REJECTED);
        assertThat(agentResult.order().getRuleTriggered())
                .isEqualTo(OrderService.RULE_CATALOG_ITEM_NOT_FOUND);
        assertThat(agentResult.order().getTotalAmount()).isEqualByComparingTo("0.00");

        Long poId = agentResult.order().getId();
        assertThat(orderRepository.findByIdAndRequesterNormalized(poId, "  ALICE-S1  "))
                .isPresent();
        assertThat(orderRepository.findByIdAndRequesterNormalized(poId, "bob-s1")).isEmpty();
        assertThat(
                        orderRepository.findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
                                "alice-s1", PageRequest.of(0, 5)))
                .extracting(po -> po.getId())
                .contains(poId);
        assertThat(
                        orderRepository.findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
                                "bob-s1", PageRequest.of(0, 5)))
                .extracting(po -> po.getId())
                .doesNotContain(poId);
    }
}
