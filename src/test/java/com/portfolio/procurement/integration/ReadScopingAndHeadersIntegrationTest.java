package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class ReadScopingAndHeadersIntegrationTest extends AbstractPostgresIntegrationTest {

    private static final String EXPECTED_CSP =
            "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; font-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'";

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    @Test
    void scopesOrdersAndAuditReadsBySubjectWithAntiIdor404AndGlobalAccessForPrivilegedRoles()
            throws Exception {
        List<Map<String, Object>> originalBudgets =
                jdbcTemplate.queryForList(
                        "SELECT id, reserved_budget, spent_budget, available_budget FROM budgets WHERE UPPER(department) = 'TI'");
        long aliceOrderId = -1L;
        long bobOrderId = -1L;
        try {
            String aliceSub = "alice-scope-" + UUID.randomUUID().toString().substring(0, 8);
            String bobSub = "bob-scope-" + UUID.randomUUID().toString().substring(0, 8);

            String aliceBearer =
                    "Bearer " + TestJwtHelper.token(aliceSub, "TI", List.of("EMPLOYEE"));
            String aliceUpperBearer =
                    "Bearer "
                            + TestJwtHelper.token(
                                    " " + aliceSub.toUpperCase() + " ", "TI", List.of("EMPLOYEE"));
            String bobBearer = "Bearer " + TestJwtHelper.token(bobSub, "TI", List.of("EMPLOYEE"));
            String managerBearer =
                    "Bearer " + TestJwtHelper.token("mgr-scope", "TI", List.of("IT_MANAGER"));
            String directorBearer =
                    "Bearer " + TestJwtHelper.token("dir-scope", "TI", List.of("IT_DIRECTOR"));
            String adminBearer =
                    "Bearer " + TestJwtHelper.token("adm-scope", "TI", List.of("ADMIN"));
            String opsBearer = "Bearer " + TestJwtHelper.token("ops-scope", "TI", List.of("OPS"));

            aliceOrderId = createOrder(aliceBearer, "notebook", 1);
            bobOrderId = createOrder(bobBearer, "notebook", 1);

            // GET /api/orders: regular user sees only own order (case-insensitive, trimmed)
            String aliceListBody =
                    mockMvc.perform(get("/api/orders").header("Authorization", aliceUpperBearer))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            JsonNode aliceOrders = objectMapper.readTree(aliceListBody);
            assertThat(aliceOrders).isNotEmpty();
            assertThat(aliceOrders)
                    .allSatisfy(n -> assertThat(n.get("requester").asText()).isEqualTo(aliceSub));

            // GET /api/orders/{id}: Anti-IDOR 404 for another user's order; 200 for own
            mockMvc.perform(
                            get("/api/orders/" + aliceOrderId)
                                    .header("Authorization", aliceUpperBearer))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.id").value(aliceOrderId));

            mockMvc.perform(get("/api/orders/" + bobOrderId).header("Authorization", aliceBearer))
                    .andExpect(status().isNotFound());

            // Privileged roles can read any order globally
            for (String privilegedBearer :
                    List.of(managerBearer, directorBearer, adminBearer, opsBearer)) {
                mockMvc.perform(
                                get("/api/orders/" + bobOrderId)
                                        .header("Authorization", privilegedBearer))
                        .andExpect(status().isOk())
                        .andExpect(jsonPath("$.id").value(bobOrderId));
            }

            // GET /api/audit: regular user sees only own audit entries
            String aliceAuditBody =
                    mockMvc.perform(get("/api/audit").header("Authorization", aliceUpperBearer))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            JsonNode aliceAudits = objectMapper.readTree(aliceAuditBody);
            assertThat(aliceAudits).isNotEmpty();
            assertThat(aliceAudits)
                    .allSatisfy(n -> assertThat(n.get("requester").asText()).isEqualTo(aliceSub));

            // Privileged role sees both Alice and Bob audit entries
            String directorAuditBody =
                    mockMvc.perform(get("/api/audit").header("Authorization", directorBearer))
                            .andExpect(status().isOk())
                            .andReturn()
                            .getResponse()
                            .getContentAsString();
            JsonNode directorAudits = objectMapper.readTree(directorAuditBody);
            assertThat(directorAudits)
                    .extracting(n -> n.get("requester").asText())
                    .contains(aliceSub, bobSub);

            // GET /api/audit/orders/{orderId}: Anti-IDOR 404 for other user's order and unknown ID
            mockMvc.perform(
                            get("/api/audit/orders/" + aliceOrderId)
                                    .header("Authorization", aliceUpperBearer))
                    .andExpect(status().isOk());

            mockMvc.perform(
                            get("/api/audit/orders/" + bobOrderId)
                                    .header("Authorization", aliceBearer))
                    .andExpect(status().isNotFound());

            mockMvc.perform(get("/api/audit/orders/999999999").header("Authorization", aliceBearer))
                    .andExpect(status().isNotFound());

            mockMvc.perform(
                            get("/api/audit/orders/" + bobOrderId)
                                    .header("Authorization", managerBearer))
                    .andExpect(status().isOk());
        } finally {
            if (aliceOrderId > 0) {
                jdbcTemplate.update(
                        "DELETE FROM audit_logs WHERE purchase_order_id = ?", aliceOrderId);
                jdbcTemplate.update(
                        "DELETE FROM idempotency_keys WHERE purchase_order_id = ?", aliceOrderId);
                jdbcTemplate.update("DELETE FROM purchase_orders WHERE id = ?", aliceOrderId);
            }
            if (bobOrderId > 0) {
                jdbcTemplate.update(
                        "DELETE FROM audit_logs WHERE purchase_order_id = ?", bobOrderId);
                jdbcTemplate.update(
                        "DELETE FROM idempotency_keys WHERE purchase_order_id = ?", bobOrderId);
                jdbcTemplate.update("DELETE FROM purchase_orders WHERE id = ?", bobOrderId);
            }
            for (Map<String, Object> row : originalBudgets) {
                jdbcTemplate.update(
                        "UPDATE budgets SET reserved_budget = ?, spent_budget = ?, available_budget = ? WHERE id = ?",
                        (BigDecimal) row.get("reserved_budget"),
                        (BigDecimal) row.get("spent_budget"),
                        (BigDecimal) row.get("available_budget"),
                        row.get("id"));
            }
        }
    }

    @Test
    void scopesBudgetReadsByJwtDepartmentAndAllowsPrivilegedRolesAcrossDepartments()
            throws Exception {
        String employeeTi = "Bearer " + TestJwtHelper.token("emp-ti", "TI", List.of("EMPLOYEE"));
        String managerTi = "Bearer " + TestJwtHelper.token("mgr-ti", "TI", List.of("IT_MANAGER"));
        String opsTi = "Bearer " + TestJwtHelper.token("ops-ti", "TI", List.of("OPS"));

        // Default (omitted) uses JWT department_id
        mockMvc.perform(get("/api/budgets").header("Authorization", employeeTi))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].department").value("TI"));

        // Matching department (case-insensitive) succeeds
        mockMvc.perform(get("/api/budgets?department=ti").header("Authorization", employeeTi))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].department").value("TI"));

        // Different department is forbidden (403)
        mockMvc.perform(
                        get("/api/budgets?department=FINANCEIRO")
                                .header("Authorization", employeeTi))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.title").value("Forbidden"));

        // Privileged roles can query any department
        mockMvc.perform(
                        get("/api/budgets?department=FINANCEIRO")
                                .header("Authorization", managerTi))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/budgets?department=RH").header("Authorization", opsTi))
                .andExpect(status().isOk());
    }

    @Test
    void scopesInventoryReadsToTiDepartmentOrPrivilegedRoles() throws Exception {
        String tiEmployee = "Bearer " + TestJwtHelper.token("inv-ti", "TI", List.of("EMPLOYEE"));
        String finEmployee =
                "Bearer " + TestJwtHelper.token("inv-fin", "Financeiro", List.of("USER"));
        String finManager =
                "Bearer " + TestJwtHelper.token("inv-fin-mgr", "Financeiro", List.of("IT_MANAGER"));
        String finAdmin =
                "Bearer " + TestJwtHelper.token("inv-fin-adm", "Financeiro", List.of("ADMIN"));

        mockMvc.perform(get("/api/inventory").header("Authorization", tiEmployee))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/inventory").header("Authorization", finEmployee))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.title").value("Forbidden"));

        mockMvc.perform(get("/api/inventory").header("Authorization", finManager))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/inventory").header("Authorization", finAdmin))
                .andExpect(status().isOk());
    }

    @Test
    void sendsExplicitSecurityHeadersIncludingCspReferrerAndPermissionsPolicy() throws Exception {
        String expectedNoStore = "no-cache, no-store, max-age=0, must-revalidate";
        mockMvc.perform(get("/index.html"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Security-Policy", EXPECTED_CSP))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(
                        header().string(
                                        "Permissions-Policy",
                                        "camera=(), microphone=(), geolocation=()"))
                .andExpect(header().string("Cache-Control", expectedNoStore))
                .andExpect(header().string("Pragma", "no-cache"))
                .andExpect(header().string("Expires", "0"));

        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", expectedNoStore));

        mockMvc.perform(get("/api/orders"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", expectedNoStore));

        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", expectedNoStore));

        for (String asset :
                new String[] {
                    "/styles/tokens.css",
                    "/styles/layout.css",
                    "/styles/components.css",
                    "/styles/views.css",
                    "/js/ui/manual-order-modal.js",
                    "/js/views/assistant.js",
                    "/js/views/orders.js",
                    "/js/views/approvals.js",
                    "/js/views/resources.js",
                    "/js/views/suppliers.js",
                    "/js/views/audit.js"
                }) {
            mockMvc.perform(get(asset))
                    .andExpect(status().isOk())
                    .andExpect(
                            header().string("Cache-Control", "max-age=0, must-revalidate, public"))
                    .andExpect(header().doesNotExist("Pragma"));
        }
    }

    private long createOrder(String bearer, String itemName, int quantity) throws Exception {
        String body =
                mockMvc.perform(
                                post("/api/orders")
                                        .header("Authorization", bearer)
                                        .header("Idempotency-Key", "scope-" + UUID.randomUUID())
                                        .contentType(MediaType.APPLICATION_JSON)
                                        .content(
                                                """
                                                {
                                                  "itemName": "%s",
                                                  "quantity": %d
                                                }
                                                """
                                                        .formatted(itemName, quantity)))
                        .andExpect(status().isCreated())
                        .andReturn()
                        .getResponse()
                        .getContentAsString();
        return objectMapper.readTree(body).get("id").asLong();
    }
}
