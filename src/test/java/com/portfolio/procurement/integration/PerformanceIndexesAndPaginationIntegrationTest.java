package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
class PerformanceIndexesAndPaginationIntegrationTest extends AbstractPostgresIntegrationTest {

    private static final List<String> EXPECTED_V15_INDEXES =
            List.of(
                    "idx_audit_logs_po_created",
                    "idx_audit_logs_requester_created",
                    "idx_audit_logs_created_desc",
                    "idx_quotes_catalog_item_supplier",
                    "idx_idempotency_keys_orphan_created",
                    "idx_po_created_desc",
                    "idx_po_requester_created_desc",
                    "idx_po_status_created_desc",
                    "idx_internal_inventory_saas_avail");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TransactionTemplate transactionTemplate;

    @Test
    void v15CreatesAllPerformanceIndexesAndDropsRedundantIndex() {
        List<String> existingIndexes =
                jdbcTemplate.queryForList(
                        "SELECT indexname FROM pg_indexes WHERE schemaname = 'public'",
                        String.class);

        assertThat(existingIndexes).containsAll(EXPECTED_V15_INDEXES);
        assertThat(existingIndexes).doesNotContain("idx_agent_conversations_owner_updated");
    }

    @Test
    void explainConfirmsIndexEligibilityForTargetQueries() {
        transactionTemplate.executeWithoutResult(
                status -> {
                    jdbcTemplate.execute("SET LOCAL enable_seqscan = off");

                    assertUsesIndex(
                            "EXPLAIN SELECT id FROM audit_logs WHERE purchase_order_id = 1 ORDER BY created_at ASC, id ASC",
                            "idx_audit_logs_po_created");
                    assertUsesIndex(
                            "EXPLAIN SELECT id FROM audit_logs WHERE LOWER(TRIM(requester)) = 'alice' ORDER BY created_at DESC, id DESC LIMIT 100",
                            "idx_audit_logs_requester_created");
                    assertUsesIndex(
                            "EXPLAIN SELECT id FROM quotes WHERE catalog_item_id = 1 AND supplier_id = 1",
                            "idx_quotes_catalog_item_supplier");
                    assertUsesIndex(
                            "EXPLAIN SELECT id FROM purchase_orders WHERE status = 'PENDING_APPROVAL' ORDER BY created_at DESC, id DESC LIMIT 200",
                            "idx_po_status_created_desc");
                    assertUsesIndex(
                            "EXPLAIN SELECT id FROM internal_inventory WHERE capability_key = 'project_management' AND inventory_type = 'SAAS_LICENSE_POOL' AND available_quantity > 0",
                            "idx_internal_inventory_saas_avail");
                });
    }

    @Test
    void ordersEndpointSupportsStatusFilterPaginationClampingAntiIdorAndDoesNotHideOldPending()
            throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String alice = "alice-pg-" + tag;
        String bob = "bob-pg-" + tag;
        String director = "dir-pg-" + tag;

        String aliceBearer = "Bearer " + TestJwtHelper.token(alice, "TI", List.of("EMPLOYEE"));
        String directorBearer =
                "Bearer " + TestJwtHelper.token(director, "TI", List.of("IT_DIRECTOR"));

        Instant oldBase = Instant.now().minus(30, ChronoUnit.DAYS);
        Instant recentBase = Instant.now().minus(1, ChronoUnit.HOURS);

        try {
            // 10 old PENDING_APPROVAL orders for alice
            for (int i = 0; i < 10; i++) {
                Instant ts = oldBase.plusSeconds(i);
                jdbcTemplate.update(
                        "INSERT INTO purchase_orders (idempotency_key, requester, department, item_name, quantity, total_amount, status, budget_state, created_at, updated_at) "
                                + "VALUES (?, ?, 'TI', 'notebook', 1, 1000.00, 'PENDING_APPROVAL', 'NONE', ?, ?)",
                        "pg-pend-" + tag + "-" + i,
                        alice,
                        Timestamp.from(ts),
                        Timestamp.from(ts));
            }
            // 101 newer APPROVED orders for bob (pushes old pending orders past default limit 100)
            for (int i = 0; i < 101; i++) {
                Instant ts = recentBase.plusSeconds(i);
                jdbcTemplate.update(
                        "INSERT INTO purchase_orders (idempotency_key, requester, department, item_name, quantity, total_amount, status, budget_state, created_at, updated_at) "
                                + "VALUES (?, ?, 'TI', 'mouse sem fio', 1, 100.00, 'APPROVED', 'NONE', ?, ?)",
                        "pg-appr-" + tag + "-" + i,
                        bob,
                        Timestamp.from(ts),
                        Timestamp.from(ts));
            }

            // Default GET /api/orders returns JSON array capped at 100
            JsonNode defaultList =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/orders")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(defaultList).hasSize(100);

            // Clamping: limit=9999 -> at most 200 (no 400); limit=0 -> default 100; page=-1 -> 0
            JsonNode clampedMax =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/orders?limit=9999&page=-1")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(clampedMax.size()).isLessThanOrEqualTo(200);
            assertThat(clampedMax.size()).isGreaterThanOrEqualTo(111);

            JsonNode clampedZero =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/orders?limit=0")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(clampedZero).hasSize(100);

            // Pagination offset
            JsonNode page0 =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/orders?limit=2&page=0")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            JsonNode page1 =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/orders?limit=2&page=1")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(page0).hasSize(2);
            assertThat(page1).hasSize(2);
            assertThat(page0.get(0).get("id").asLong())
                    .isNotEqualTo(page1.get(0).get("id").asLong());
            assertThat(page0.get(1).get("id").asLong())
                    .isNotEqualTo(page1.get(0).get("id").asLong());

            // RT-03: old PENDING_APPROVAL orders are NOT hidden behind 101 newer APPROVED orders
            JsonNode pendingForDirector =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/orders?status=PENDING_APPROVAL&limit=200")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(pendingForDirector)
                    .filteredOn(n -> alice.equals(n.get("requester").asText()))
                    .hasSize(10);

            // Anti-IDOR: alice only sees her own orders across pages and status filters
            JsonNode aliceOrders =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/orders?status=APPROVED&limit=200&page=0")
                                                    .header("Authorization", aliceBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(aliceOrders).isEmpty();

            JsonNode alicePending =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/orders?status=PENDING_APPROVAL&limit=5&page=1")
                                                    .header("Authorization", aliceBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(alicePending).hasSize(5);
            assertThat(alicePending)
                    .allSatisfy(n -> assertThat(n.get("requester").asText()).isEqualTo(alice));
        } finally {
            jdbcTemplate.update(
                    "DELETE FROM purchase_orders WHERE idempotency_key LIKE ?",
                    "pg-%-" + tag + "-%");
        }
    }

    @Test
    void auditInclusionRequestsAndInventoryEndpointsSupportPaginationAndAntiIdor()
            throws Exception {
        String tag = UUID.randomUUID().toString().substring(0, 8);
        String alice = "alice-lst-" + tag;
        String bob = "bob-lst-" + tag;
        String director = "dir-lst-" + tag;

        String aliceBearer = "Bearer " + TestJwtHelper.token(alice, "TI", List.of("EMPLOYEE"));
        String directorBearer =
                "Bearer " + TestJwtHelper.token(director, "TI", List.of("IT_DIRECTOR"));

        try {
            // Seed audit logs
            for (int i = 0; i < 4; i++) {
                jdbcTemplate.update(
                        "INSERT INTO audit_logs (requester, decision, rule_triggered, agent_justification, prompt_tokens, completion_tokens, estimated_cost_usd) "
                                + "VALUES (?, 'APPROVED', 'TEST_RULE', 'ok', 0, 0, ?)",
                        i % 2 == 0 ? alice : bob,
                        BigDecimal.ZERO);
            }
            // Seed inclusion requests
            for (int i = 0; i < 4; i++) {
                jdbcTemplate.update(
                        "INSERT INTO catalog_inclusion_requests (item_name, estimated_quantity, justification, requester_sub, department, status) "
                                + "VALUES (?, 1, 'need tool', ?, 'TI', ?)",
                        "Tool-" + tag + "-" + i,
                        i % 2 == 0 ? alice : bob,
                        i < 2 ? "APPROVED" : "REJECTED");
            }

            // GET /api/audit pagination + anti-IDOR
            JsonNode auditPage =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/audit?limit=2&page=0")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(auditPage).hasSize(2);

            JsonNode aliceAudit =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/audit?limit=1&page=0")
                                                    .header("Authorization", aliceBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(aliceAudit).hasSize(1);
            assertThat(aliceAudit.get(0).get("requester").asText()).isEqualTo(alice);

            // GET /api/catalog/inclusion-requests pagination + status + anti-IDOR
            JsonNode incPage =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/catalog/inclusion-requests?status=APPROVED&limit=1&page=0")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(incPage).hasSize(1);
            assertThat(incPage.get(0).get("status").asText()).isEqualTo("APPROVED");

            JsonNode aliceInc =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/catalog/inclusion-requests?limit=200")
                                                    .header("Authorization", aliceBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(aliceInc)
                    .hasSize(2)
                    .allSatisfy(n -> assertThat(n.get("requesterSub").asText()).isEqualTo(alice));

            // GET /api/inventory pagination + clamping
            JsonNode invPage0 =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/inventory?limit=1&page=0")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            JsonNode invPage1 =
                    readJsonArray(
                            mockMvc.perform(
                                            get("/api/inventory?limit=1&page=1")
                                                    .header("Authorization", directorBearer))
                                    .andExpect(status().isOk())
                                    .andReturn()
                                    .getResponse()
                                    .getContentAsString());
            assertThat(invPage0).hasSize(1);
            assertThat(invPage1).hasSize(1);
            assertThat(invPage0.get(0).get("id").asLong())
                    .isLessThan(invPage1.get(0).get("id").asLong());
        } finally {
            jdbcTemplate.update(
                    "DELETE FROM catalog_inclusion_requests WHERE item_name LIKE ?",
                    "Tool-" + tag + "-%");
            jdbcTemplate.update("DELETE FROM audit_logs WHERE requester IN (?, ?)", alice, bob);
        }
    }

    @Test
    void directCreateOrderReturns404ForNonexistentSupplierId() throws Exception {
        String bearer =
                "Bearer "
                        + TestJwtHelper.token(
                                "alice-404-" + UUID.randomUUID().toString().substring(0, 8),
                                "TI",
                                List.of("EMPLOYEE"));
        String body =
                """
                {
                  "itemName": "notebook",
                  "quantity": 1,
                  "supplierId": 999999
                }
                """;

        mockMvc.perform(
                        post("/api/orders")
                                .header("Authorization", bearer)
                                .header("Idempotency-Key", "idem-404-" + UUID.randomUUID())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(body))
                .andExpect(status().isNotFound());
    }

    private void assertUsesIndex(String explainSql, String expectedIndexName) {
        List<String> planLines = jdbcTemplate.queryForList(explainSql, String.class);
        String plan = String.join("\n", planLines);
        assertThat(plan)
                .as("Expected plan for [%s] to reference index [%s]", explainSql, expectedIndexName)
                .contains(expectedIndexName);
        assertThat(plan)
                .as("Expected index/bitmap scan in plan for [%s]", explainSql)
                .containsAnyOf("Index Scan", "Index Only Scan", "Bitmap Index Scan");
    }

    private JsonNode readJsonArray(String body) throws Exception {
        JsonNode node = objectMapper.readTree(body);
        assertThat(node.isArray()).isTrue();
        return node;
    }
}
