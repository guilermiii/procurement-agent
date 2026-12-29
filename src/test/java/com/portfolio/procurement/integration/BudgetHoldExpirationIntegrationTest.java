package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.BudgetState;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.service.BudgetHoldExpirationJob;
import com.portfolio.procurement.service.OrderService;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class BudgetHoldExpirationIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private TestRestTemplate restTemplate;

    @Autowired private JdbcTemplate jdbcTemplate;

    @Autowired private BudgetHoldExpirationJob expirationJob;

    @Autowired private ObjectMapper objectMapper;

    private ResponseEntity<OrderResponse> postOrder(String key, CreateOrderRequest body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        headers.setBearerAuth(
                TestJwtHelper.token(body.requester(), body.department(), List.of("EMPLOYEE")));
        return restTemplate.exchange(
                "/api/orders",
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                OrderResponse.class);
    }

    private ResponseEntity<String> postDecision(Long orderId, ApprovalDecisionRequest body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(
                TestJwtHelper.token(body.approver(), "TI", List.of(body.approverRole().name())));
        return restTemplate.exchange(
                "/api/approvals/{id}/decision",
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                String.class,
                orderId);
    }

    private BigDecimal reservedBudget(String department, String expenseType) {
        return jdbcTemplate.queryForObject(
                "SELECT reserved_budget FROM budgets WHERE UPPER(department) = UPPER(?) AND expense_type = ?",
                BigDecimal.class,
                department,
                expenseType);
    }

    private BigDecimal availableBudget(String department, String expenseType) {
        return jdbcTemplate.queryForObject(
                "SELECT available_budget FROM budgets WHERE UPPER(department) = UPPER(?) AND expense_type = ?",
                BigDecimal.class,
                department,
                expenseType);
    }

    private void assertBudgetInvariant(String department, String expenseType) {
        Map<String, Object> row =
                jdbcTemplate.queryForMap(
                        "SELECT total_budget, reserved_budget, spent_budget, available_budget "
                                + "FROM budgets WHERE UPPER(department) = UPPER(?) AND expense_type = ?",
                        department,
                        expenseType);
        BigDecimal total = (BigDecimal) row.get("total_budget");
        BigDecimal reserved = (BigDecimal) row.get("reserved_budget");
        BigDecimal spent = (BigDecimal) row.get("spent_budget");
        BigDecimal available = (BigDecimal) row.get("available_budget");
        assertThat(reserved.add(spent).add(available)).isEqualByComparingTo(total);
    }

    @Test
    void shouldExpireOverdueHoldReleaseBudgetAndWriteAuditLog() {
        String key = "ttl-exp-" + UUID.randomUUID();
        String requester = "ttl-user-" + UUID.randomUUID();
        BigDecimal reservedBefore = reservedBudget("TI", "CAPEX");
        BigDecimal availableBefore = availableBudget("TI", "CAPEX");

        CreateOrderRequest req =
                new CreateOrderRequest(
                        requester,
                        "TI",
                        "monitor 27 polegadas",
                        1,
                        null,
                        null,
                        "ttl test",
                        0,
                        0,
                        BigDecimal.ZERO);
        ResponseEntity<OrderResponse> created = postOrder(key, req);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).isNotNull();
        Long orderId = created.getBody().id();
        BigDecimal amount = created.getBody().totalAmount();

        assertThat(reservedBudget("TI", "CAPEX")).isEqualByComparingTo(reservedBefore.add(amount));

        // Force hold_expires_at into the past
        jdbcTemplate.update(
                "UPDATE purchase_orders SET hold_expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(60)),
                orderId);

        // Before sweep: approval endpoint must return 409 Conflict
        ApprovalDecisionRequest approveReq =
                new ApprovalDecisionRequest("manager-1", ApproverRole.IT_MANAGER, true, "late");
        ResponseEntity<String> earlyApprove = postDecision(orderId, approveReq);
        assertThat(earlyApprove.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // Run expiration job
        int expiredCount = expirationJob.expireDueHolds();
        assertThat(expiredCount).isGreaterThanOrEqualTo(1);

        Map<String, Object> po =
                jdbcTemplate.queryForMap(
                        "SELECT status, budget_state, rejection_reason, rule_triggered FROM purchase_orders WHERE id = ?",
                        orderId);
        assertThat(po.get("status")).isEqualTo(OrderStatus.REJECTED.name());
        assertThat(po.get("budget_state")).isEqualTo(BudgetState.RELEASED.name());
        assertThat(po.get("rejection_reason")).isEqualTo(BudgetHoldExpirationJob.EXPIRATION_REASON);
        assertThat(po.get("rule_triggered")).isEqualTo(OrderService.RULE_BUDGET_HOLD_EXPIRED);

        assertThat(reservedBudget("TI", "CAPEX")).isEqualByComparingTo(reservedBefore);
        assertThat(availableBudget("TI", "CAPEX")).isEqualByComparingTo(availableBefore);
        assertBudgetInvariant("TI", "CAPEX");

        Integer auditCount =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM audit_logs WHERE purchase_order_id = ? AND decision = ? AND requester = ?",
                        Integer.class,
                        orderId,
                        BudgetHoldExpirationJob.DECISION_EXPIRED,
                        BudgetHoldExpirationJob.SYSTEM_REQUESTER);
        assertThat(auditCount).isEqualTo(1);

        // After sweep: rejecting an already expired order must also return 409 Conflict
        ApprovalDecisionRequest rejectReq =
                new ApprovalDecisionRequest("manager-1", ApproverRole.IT_MANAGER, false, "late");
        ResponseEntity<String> lateReject = postDecision(orderId, rejectReq);
        assertThat(lateReject.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void concurrentSweepJobsShouldExpireEachOrderExactlyOnce() throws Exception {
        String key = "ttl-conc-" + UUID.randomUUID();
        String requester = "ttl-conc-user-" + UUID.randomUUID();
        BigDecimal reservedBefore = reservedBudget("TI", "CAPEX");

        CreateOrderRequest req =
                new CreateOrderRequest(
                        requester,
                        "TI",
                        "monitor 27 polegadas",
                        1,
                        null,
                        null,
                        "ttl conc",
                        0,
                        0,
                        BigDecimal.ZERO);
        ResponseEntity<OrderResponse> created = postOrder(key, req);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        Long orderId = created.getBody().id();

        jdbcTemplate.update(
                "UPDATE purchase_orders SET hold_expires_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minusSeconds(120)),
                orderId);

        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> f1 =
                    pool.submit(
                            () -> {
                                start.await(5, TimeUnit.SECONDS);
                                return expirationJob.expireDueHolds();
                            });
            Future<Integer> f2 =
                    pool.submit(
                            () -> {
                                start.await(5, TimeUnit.SECONDS);
                                return expirationJob.expireDueHolds();
                            });
            start.countDown();
            int totalExpired = f1.get(15, TimeUnit.SECONDS) + f2.get(15, TimeUnit.SECONDS);
            assertThat(totalExpired).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        assertThat(reservedBudget("TI", "CAPEX")).isEqualByComparingTo(reservedBefore);
        assertBudgetInvariant("TI", "CAPEX");
    }

    @Test
    void shouldSerializeHoldExpiresAtAsIsoStringWhenPendingAndNullWhenCleared() throws Exception {
        String key = "ttl-json-" + UUID.randomUUID();
        String requester = "ttl-json-user-" + UUID.randomUUID();

        CreateOrderRequest req =
                new CreateOrderRequest(
                        requester,
                        "TI",
                        "monitor 27 polegadas",
                        1,
                        null,
                        null,
                        "ttl json serialization",
                        0,
                        0,
                        BigDecimal.ZERO);
        ResponseEntity<OrderResponse> created = postOrder(key, req);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(created.getBody()).isNotNull();
        Long orderId = created.getBody().id();

        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(TestJwtHelper.token(requester, "TI", List.of("EMPLOYEE")));
        ResponseEntity<String> getPending =
                restTemplate.exchange(
                        "/api/orders/{id}",
                        HttpMethod.GET,
                        new HttpEntity<>(headers),
                        String.class,
                        orderId);
        assertThat(getPending.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode pendingNode = objectMapper.readTree(getPending.getBody());
        assertThat(pendingNode.has("holdExpiresAt")).isTrue();
        assertThat(pendingNode.get("holdExpiresAt").isTextual()).isTrue();
        assertThat(OffsetDateTime.parse(pendingNode.get("holdExpiresAt").asText()))
                .isCloseTo(created.getBody().holdExpiresAt(), within(1, ChronoUnit.MICROS));

        jdbcTemplate.update(
                "UPDATE purchase_orders SET hold_expires_at = NULL WHERE id = ?", orderId);
        ResponseEntity<String> getWithoutHold =
                restTemplate.exchange(
                        "/api/orders/{id}",
                        HttpMethod.GET,
                        new HttpEntity<>(headers),
                        String.class,
                        orderId);
        assertThat(getWithoutHold.getStatusCode()).isEqualTo(HttpStatus.OK);
        JsonNode nullHoldNode = objectMapper.readTree(getWithoutHold.getBody());
        assertThat(nullHoldNode.has("holdExpiresAt")).isTrue();
        assertThat(nullHoldNode.get("holdExpiresAt").isNull()).isTrue();
    }

    @Test
    void shouldExpireMultipleBucketsInCanonicalOrderAndPreserveAccountingInvariants() {
        BigDecimal capexReservedBefore = reservedBudget("TI", "CAPEX");
        BigDecimal capexAvailableBefore = availableBudget("TI", "CAPEX");
        BigDecimal opexReservedBefore = reservedBudget("TI", "OPEX");
        BigDecimal opexAvailableBefore = availableBudget("TI", "OPEX");

        // Create 2 CAPEX pending holds (monitor 27 polegadas)
        ResponseEntity<OrderResponse> capex1 =
                postOrder(
                        "ttl-mb-c1-" + UUID.randomUUID(),
                        new CreateOrderRequest(
                                "mb-user-c1-" + UUID.randomUUID(),
                                "TI",
                                "monitor 27 polegadas",
                                1,
                                null,
                                null,
                                "multi-bucket capex 1",
                                0,
                                0,
                                BigDecimal.ZERO));
        ResponseEntity<OrderResponse> capex2 =
                postOrder(
                        "ttl-mb-c2-" + UUID.randomUUID(),
                        new CreateOrderRequest(
                                "mb-user-c2-" + UUID.randomUUID(),
                                "TI",
                                "monitor 27 polegadas",
                                1,
                                null,
                                null,
                                "multi-bucket capex 2",
                                0,
                                0,
                                BigDecimal.ZERO));
        assertThat(capex1.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(capex2.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(capex1.getBody().status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(capex2.getBody().status()).isEqualTo(OrderStatus.PENDING_APPROVAL);

        // Create 2 OPEX pending holds (mouse sem fio qty 10 -> > 500 -> PENDING_APPROVAL)
        ResponseEntity<OrderResponse> opex1 =
                postOrder(
                        "ttl-mb-o1-" + UUID.randomUUID(),
                        new CreateOrderRequest(
                                "mb-user-o1-" + UUID.randomUUID(),
                                "TI",
                                "mouse sem fio",
                                10,
                                null,
                                null,
                                "multi-bucket opex 1",
                                0,
                                0,
                                BigDecimal.ZERO));
        ResponseEntity<OrderResponse> opex2 =
                postOrder(
                        "ttl-mb-o2-" + UUID.randomUUID(),
                        new CreateOrderRequest(
                                "mb-user-o2-" + UUID.randomUUID(),
                                "TI",
                                "mouse sem fio",
                                10,
                                null,
                                null,
                                "multi-bucket opex 2",
                                0,
                                0,
                                BigDecimal.ZERO));
        assertThat(opex1.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(opex2.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(opex1.getBody().status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(opex2.getBody().status()).isEqualTo(OrderStatus.PENDING_APPROVAL);

        Timestamp past = Timestamp.from(Instant.now().minusSeconds(120));
        // Normalize mixed-case/whitespace department in DB for one row in each bucket
        jdbcTemplate.update(
                "UPDATE purchase_orders SET hold_expires_at = ?, department = ' ti ' WHERE id = ?",
                past,
                capex1.getBody().id());
        jdbcTemplate.update(
                "UPDATE purchase_orders SET hold_expires_at = ? WHERE id IN (?, ?, ?)",
                past,
                capex2.getBody().id(),
                opex1.getBody().id(),
                opex2.getBody().id());

        int expired = expirationJob.expireDueHolds();
        assertThat(expired).isGreaterThanOrEqualTo(4);

        for (Long id :
                List.of(
                        capex1.getBody().id(),
                        capex2.getBody().id(),
                        opex1.getBody().id(),
                        opex2.getBody().id())) {
            Map<String, Object> row =
                    jdbcTemplate.queryForMap(
                            "SELECT status, budget_state, rule_triggered FROM purchase_orders WHERE id = ?",
                            id);
            assertThat(row.get("status")).isEqualTo(OrderStatus.REJECTED.name());
            assertThat(row.get("budget_state")).isEqualTo(BudgetState.RELEASED.name());
            assertThat(row.get("rule_triggered")).isEqualTo(OrderService.RULE_BUDGET_HOLD_EXPIRED);
        }

        assertThat(reservedBudget("TI", "CAPEX")).isEqualByComparingTo(capexReservedBefore);
        assertThat(availableBudget("TI", "CAPEX")).isEqualByComparingTo(capexAvailableBefore);
        assertThat(reservedBudget("TI", "OPEX")).isEqualByComparingTo(opexReservedBefore);
        assertThat(availableBudget("TI", "OPEX")).isEqualByComparingTo(opexAvailableBefore);
        assertBudgetInvariant("TI", "CAPEX");
        assertBudgetInvariant("TI", "OPEX");
    }
}
