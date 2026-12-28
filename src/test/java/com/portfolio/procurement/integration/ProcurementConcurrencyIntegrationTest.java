package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.BudgetState;
import com.portfolio.procurement.model.OrderStatus;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.ai.openai.api-key=test-dummy-key",
            "spring.ai.openai.base-url=http://localhost:0",
            "procurement.security.jwt.secret=" + TestJwtHelper.TEST_SECRET
        })
class ProcurementConcurrencyIntegrationTest {

    @Container @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine");

    @Autowired private TestRestTemplate restTemplate;

    @Autowired private JdbcTemplate jdbcTemplate;

    private HttpHeaders idempHeaders(String key, String requester, String department) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        headers.setBearerAuth(
                TestJwtHelper.token(requester.trim(), department.trim(), List.of("EMPLOYEE")));
        return headers;
    }

    private ResponseEntity<OrderResponse> postOrder(String key, CreateOrderRequest body) {
        return restTemplate.exchange(
                "/api/orders",
                HttpMethod.POST,
                new HttpEntity<>(body, idempHeaders(key, body.requester(), body.department())),
                OrderResponse.class);
    }

    private <T> ResponseEntity<T> postDecision(
            Long orderId, ApprovalDecisionRequest body, Class<T> responseType) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(
                TestJwtHelper.token(
                        body.approver().trim(), "TI", List.of(body.approverRole().name())));
        return restTemplate.exchange(
                "/api/approvals/{id}/decision",
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                responseType,
                orderId);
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
        assertThat(reserved.add(spent).add(available))
                .as(
                        "Budget invariant violated for %s/%s: reserved=%s, spent=%s, available=%s, total=%s",
                        department, expenseType, reserved, spent, available, total)
                .isEqualByComparingTo(total);
    }

    @Test
    void idempotencyKeyRace_shouldReturnOne201AndRest200WithSinglePo() throws Exception {
        int threads = 5;
        String key = "conc-idemp-" + UUID.randomUUID();
        String requester = "race-user-" + UUID.randomUUID();
        CreateOrderRequest req =
                new CreateOrderRequest(
                        requester,
                        "TI",
                        "mouse sem fio",
                        1,
                        null,
                        null,
                        "race",
                        0,
                        0,
                        BigDecimal.ZERO);

        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<ResponseEntity<OrderResponse>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    start.await(5, TimeUnit.SECONDS);
                                    return postOrder(key, req);
                                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<ResponseEntity<OrderResponse>> responses = new ArrayList<>();
            for (Future<ResponseEntity<OrderResponse>> f : futures) {
                responses.add(f.get(15, TimeUnit.SECONDS));
            }

            long createdCount =
                    responses.stream().filter(r -> r.getStatusCode() == HttpStatus.CREATED).count();
            long okCount =
                    responses.stream().filter(r -> r.getStatusCode() == HttpStatus.OK).count();

            assertThat(createdCount).isEqualTo(1);
            assertThat(okCount).isEqualTo(threads - 1);

            Set<Long> orderIds =
                    responses.stream().map(r -> r.getBody().id()).collect(Collectors.toSet());
            assertThat(orderIds).hasSize(1);

            Integer poCount =
                    jdbcTemplate.queryForObject(
                            "SELECT COUNT(*) FROM purchase_orders WHERE idempotency_key = ?",
                            Integer.class,
                            key);
            assertThat(poCount).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void decideApprovalDoubleClick_shouldDebitReservationOnlyOnce() throws Exception {
        String requester = "dblclick-user-" + UUID.randomUUID();
        CreateOrderRequest req =
                new CreateOrderRequest(
                        requester,
                        "TI",
                        "notebook",
                        1,
                        null,
                        null,
                        "dblclick",
                        0,
                        0,
                        BigDecimal.ZERO);
        ResponseEntity<OrderResponse> created = postOrder("conc-dbl-" + UUID.randomUUID(), req);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        OrderResponse order = created.getBody();
        assertThat(order).isNotNull();
        assertThat(order.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(order.budgetState()).isEqualTo(BudgetState.RESERVED);

        Map<String, Object> before =
                jdbcTemplate.queryForMap(
                        "SELECT reserved_budget, spent_budget FROM budgets WHERE UPPER(department) = 'TI' AND expense_type = 'CAPEX'");
        BigDecimal reservedBefore = (BigDecimal) before.get("reserved_budget");
        BigDecimal spentBefore = (BigDecimal) before.get("spent_budget");

        int threads = 2;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            ApprovalDecisionRequest decision =
                    new ApprovalDecisionRequest(
                            "helena.diretora", ApproverRole.IT_DIRECTOR, true, "aprovado");
            List<Future<ResponseEntity<OrderResponse>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    start.await(5, TimeUnit.SECONDS);
                                    return postDecision(order.id(), decision, OrderResponse.class);
                                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<ResponseEntity<OrderResponse>> f : futures) {
                ResponseEntity<OrderResponse> resp = f.get(15, TimeUnit.SECONDS);
                assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
                assertThat(resp.getBody()).isNotNull();
                assertThat(resp.getBody().status()).isEqualTo(OrderStatus.APPROVED);
                assertThat(resp.getBody().budgetState()).isEqualTo(BudgetState.DEBITED);
            }
        } finally {
            pool.shutdownNow();
        }

        Map<String, Object> after =
                jdbcTemplate.queryForMap(
                        "SELECT reserved_budget, spent_budget FROM budgets WHERE UPPER(department) = 'TI' AND expense_type = 'CAPEX'");
        BigDecimal reservedAfter = (BigDecimal) after.get("reserved_budget");
        BigDecimal spentAfter = (BigDecimal) after.get("spent_budget");

        assertThat(reservedBefore.subtract(reservedAfter))
                .isEqualByComparingTo(order.totalAmount());
        assertThat(spentAfter.subtract(spentBefore)).isEqualByComparingTo(order.totalAmount());
        assertBudgetInvariant("TI", "CAPEX");
    }

    @Test
    void crossBucketCapexAndOpex_shouldSerializeWithAdvisoryLockAndPreserveInvariant()
            throws Exception {
        String baseRequester = "cross-" + UUID.randomUUID();
        CreateOrderRequest capexReq =
                new CreateOrderRequest(
                        "  " + baseRequester.toUpperCase() + "  ",
                        "TI",
                        "notebook",
                        1,
                        null,
                        null,
                        "capex cross",
                        0,
                        0,
                        BigDecimal.ZERO);
        CreateOrderRequest opexReq =
                new CreateOrderRequest(
                        baseRequester.toLowerCase(),
                        "TI",
                        "mouse sem fio",
                        1,
                        null,
                        null,
                        "opex cross",
                        0,
                        0,
                        BigDecimal.ZERO);

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ResponseEntity<OrderResponse>> fCapex =
                    pool.submit(
                            () -> {
                                ready.countDown();
                                start.await(5, TimeUnit.SECONDS);
                                return postOrder("conc-cross-capex-" + UUID.randomUUID(), capexReq);
                            });
            Future<ResponseEntity<OrderResponse>> fOpex =
                    pool.submit(
                            () -> {
                                ready.countDown();
                                start.await(5, TimeUnit.SECONDS);
                                return postOrder("conc-cross-opex-" + UUID.randomUUID(), opexReq);
                            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            ResponseEntity<OrderResponse> rCapex = fCapex.get(15, TimeUnit.SECONDS);
            ResponseEntity<OrderResponse> rOpex = fOpex.get(15, TimeUnit.SECONDS);

            assertThat(rCapex.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(rOpex.getStatusCode()).isEqualTo(HttpStatus.CREATED);
            assertThat(rCapex.getBody()).isNotNull();
            assertThat(rOpex.getBody()).isNotNull();
        } finally {
            pool.shutdownNow();
        }

        assertBudgetInvariant("TI", "CAPEX");
        assertBudgetInvariant("TI", "OPEX");
    }

    @Test
    void sodStorm15Threads_shouldAllReturn422WithoutDeadlockAndRecord15AuditLogs()
            throws Exception {
        String requester = "sod-storm-" + UUID.randomUUID();
        CreateOrderRequest req =
                new CreateOrderRequest(
                        requester,
                        "TI",
                        "notebook",
                        1,
                        null,
                        null,
                        "sod storm",
                        0,
                        0,
                        BigDecimal.ZERO);
        ResponseEntity<OrderResponse> created = postOrder("conc-sod-" + UUID.randomUUID(), req);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        OrderResponse order = created.getBody();
        assertThat(order).isNotNull();
        assertThat(order.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(order.budgetState()).isEqualTo(BudgetState.RESERVED);

        int threads = 15;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            ApprovalDecisionRequest selfApprove =
                    new ApprovalDecisionRequest(
                            requester, ApproverRole.IT_DIRECTOR, true, "auto-aprovacao");
            List<Future<ResponseEntity<String>>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(
                        pool.submit(
                                () -> {
                                    ready.countDown();
                                    start.await(5, TimeUnit.SECONDS);
                                    return postDecision(order.id(), selfApprove, String.class);
                                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            for (Future<ResponseEntity<String>> f : futures) {
                ResponseEntity<String> resp = f.get(30, TimeUnit.SECONDS);
                assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
            }
        } finally {
            pool.shutdownNow();
        }

        Map<String, Object> poState =
                jdbcTemplate.queryForMap(
                        "SELECT status, budget_state FROM purchase_orders WHERE id = ?",
                        order.id());
        assertThat(poState.get("status")).isEqualTo(OrderStatus.PENDING_APPROVAL.name());
        assertThat(poState.get("budget_state")).isEqualTo(BudgetState.RESERVED.name());

        Integer deniedLogs =
                jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM audit_logs WHERE purchase_order_id = ? AND decision = 'APPROVAL_DENIED'",
                        Integer.class,
                        order.id());
        assertThat(deniedLogs).isEqualTo(threads);
    }
}
