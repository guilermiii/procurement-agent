package com.portfolio.procurement.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.portfolio.procurement.dto.ApprovalDecisionRequest;
import com.portfolio.procurement.dto.BudgetResponse;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.dto.InventoryResponse;
import com.portfolio.procurement.dto.OrderResponse;
import com.portfolio.procurement.model.ApproverRole;
import com.portfolio.procurement.model.BudgetState;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.OrderStatus;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ProcurementE2EIntegrationTest extends AbstractPostgresIntegrationTest {

    @Autowired private TestRestTemplate restTemplate;

    private HttpHeaders idempHeaders(String key, String requester, String department) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Idempotency-Key", key);
        headers.setBearerAuth(TestJwtHelper.token(requester, department, List.of("EMPLOYEE")));
        return headers;
    }

    private HttpEntity<Void> authEntity() {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(TestJwtHelper.token("reader", "TI", List.of("IT_COORDINATOR")));
        return new HttpEntity<>(headers);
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
                TestJwtHelper.token(body.approver(), "TI", List.of(body.approverRole().name())));
        return restTemplate.exchange(
                "/api/approvals/{id}/decision",
                HttpMethod.POST,
                new HttpEntity<>(body, headers),
                responseType,
                orderId);
    }

    @Test
    void slice1_shouldRejectNonTiInPhase1Without404() {
        String key = "e2e-fin-" + UUID.randomUUID();
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "ana.fin",
                        "Financeiro",
                        "caderno-inexistente",
                        1,
                        null,
                        null,
                        "uso",
                        0,
                        0,
                        BigDecimal.ZERO);

        ResponseEntity<OrderResponse> resp = postOrder(key, req);

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(resp.getBody().ruleTriggered()).isEqualTo("DEPARTMENT_NOT_ALLOWED");
        assertThat(resp.getBody().totalAmount()).isEqualByComparingTo("0.00");
    }

    @Test
    void slice1_shouldAutoApproveReplayIdempotentlyAndReturn409OnDivergentPayload() {
        String key = "e2e-mouse-" + UUID.randomUUID();
        CreateOrderRequest req =
                new CreateOrderRequest(
                        "user-" + UUID.randomUUID(),
                        "TI",
                        "mouse sem fio",
                        1,
                        null,
                        null,
                        "auto",
                        0,
                        0,
                        BigDecimal.ZERO);

        ResponseEntity<OrderResponse> first = postOrder(key, req);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(first.getBody()).isNotNull();
        assertThat(first.getBody().status()).isEqualTo(OrderStatus.APPROVED);
        assertThat(first.getBody().expenseType()).isEqualTo(ExpenseType.OPEX);
        assertThat(first.getBody().totalAmount()).isEqualByComparingTo("150.00");
        assertThat(first.getBody().budgetState()).isEqualTo(BudgetState.DEBITED);

        // Replay with exact same payload -> 200 OK
        ResponseEntity<OrderResponse> replay = postOrder(key, req);
        assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replay.getBody()).isNotNull();
        assertThat(replay.getBody().id()).isEqualTo(first.getBody().id());

        // Same key with divergent payload -> 409 Conflict
        CreateOrderRequest divergent =
                new CreateOrderRequest(
                        req.requester(),
                        "TI",
                        "mouse sem fio",
                        2,
                        null,
                        null,
                        "diff",
                        0,
                        0,
                        BigDecimal.ZERO);
        ResponseEntity<String> conflict =
                restTemplate.exchange(
                        "/api/orders",
                        HttpMethod.POST,
                        new HttpEntity<>(
                                divergent,
                                idempHeaders(key, divergent.requester(), divergent.department())),
                        String.class);
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    @Test
    void slice2_and_slice3_shouldReserveCapexEnforceSodAndRoleHierarchyThenCommit() {
        ResponseEntity<List<BudgetResponse>> budgetsResp =
                restTemplate.exchange(
                        "/api/budgets?department=TI",
                        HttpMethod.GET,
                        authEntity(),
                        new ParameterizedTypeReference<>() {});
        assertThat(budgetsResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(budgetsResp.getBody()).hasSize(2);

        String requester = "carlos-" + UUID.randomUUID();
        CreateOrderRequest req =
                new CreateOrderRequest(
                        requester,
                        "TI",
                        "notebook",
                        1,
                        null,
                        null,
                        "dev novo",
                        0,
                        0,
                        BigDecimal.ZERO);
        ResponseEntity<OrderResponse> created = postOrder("e2e-nb-" + UUID.randomUUID(), req);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        OrderResponse order = created.getBody();
        assertThat(order).isNotNull();
        assertThat(order.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(order.expenseType()).isEqualTo(ExpenseType.CAPEX);
        assertThat(order.requiredApproverRole()).isEqualTo(ApproverRole.IT_DIRECTOR);
        assertThat(order.budgetState()).isEqualTo(BudgetState.RESERVED);

        // SoD violation -> 422
        ResponseEntity<String> sodResp =
                postDecision(
                        order.id(),
                        new ApprovalDecisionRequest(
                                requester, ApproverRole.IT_DIRECTOR, true, "self"),
                        String.class);
        assertThat(sodResp.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        // Insufficient role -> 422 (IT_COORDINATOR and IT_MANAGER on IT_DIRECTOR order)
        ResponseEntity<String> coordRoleResp =
                postDecision(
                        order.id(),
                        new ApprovalDecisionRequest(
                                "coord.ti", ApproverRole.IT_COORDINATOR, true, "try"),
                        String.class);
        assertThat(coordRoleResp.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        ResponseEntity<String> roleResp =
                postDecision(
                        order.id(),
                        new ApprovalDecisionRequest(
                                "gestor.ti", ApproverRole.IT_MANAGER, true, "try"),
                        String.class);
        assertThat(roleResp.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        // Valid IT_DIRECTOR approval -> 200 OK & DEBITED
        ResponseEntity<OrderResponse> approved =
                postDecision(
                        order.id(),
                        new ApprovalDecisionRequest(
                                "helena.diretora", ApproverRole.IT_DIRECTOR, true, "ok"),
                        OrderResponse.class);
        assertThat(approved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(approved.getBody()).isNotNull();
        assertThat(approved.getBody().status()).isEqualTo(OrderStatus.APPROVED);
        assertThat(approved.getBody().budgetState()).isEqualTo(BudgetState.DEBITED);

        // Duplicate approval click -> idempotent 200 OK
        ResponseEntity<OrderResponse> dup =
                postDecision(
                        order.id(),
                        new ApprovalDecisionRequest(
                                "helena.diretora", ApproverRole.IT_DIRECTOR, true, "ok"),
                        OrderResponse.class);
        assertThat(dup.getStatusCode()).isEqualTo(HttpStatus.OK);

        // IT_COORDINATOR tier (R$ 500.01..2000.00): monitor 27 polegadas = R$ 1800.00
        String coordRequester = "coord-req-" + UUID.randomUUID();
        ResponseEntity<OrderResponse> coordCreated =
                postOrder(
                        "e2e-coord-" + UUID.randomUUID(),
                        new CreateOrderRequest(
                                coordRequester,
                                "TI",
                                "monitor 27 polegadas",
                                1,
                                null,
                                null,
                                "monitor novo",
                                0,
                                0,
                                BigDecimal.ZERO));
        assertThat(coordCreated.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        OrderResponse coordOrder = coordCreated.getBody();
        assertThat(coordOrder).isNotNull();
        assertThat(coordOrder.status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(coordOrder.requiredApproverRole()).isEqualTo(ApproverRole.IT_COORDINATOR);
        assertThat(coordOrder.ruleTriggered()).isEqualTo("COORDINATOR_APPROVAL_UP_TO_2000");

        // Coordinator SoD -> 422
        ResponseEntity<String> coordSod =
                postDecision(
                        coordOrder.id(),
                        new ApprovalDecisionRequest(
                                coordRequester, ApproverRole.IT_COORDINATOR, true, "self"),
                        String.class);
        assertThat(coordSod.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);

        // Coordinator approves IT_COORDINATOR order -> 200 OK (validates V17 CHECK constraint)
        ResponseEntity<OrderResponse> coordApproved =
                postDecision(
                        coordOrder.id(),
                        new ApprovalDecisionRequest(
                                "coord.aprovador", ApproverRole.IT_COORDINATOR, true, "ok"),
                        OrderResponse.class);
        assertThat(coordApproved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(coordApproved.getBody()).isNotNull();
        assertThat(coordApproved.getBody().status()).isEqualTo(OrderStatus.APPROVED);
        assertThat(coordApproved.getBody().approvedRole()).isEqualTo(ApproverRole.IT_COORDINATOR);
    }

    @Test
    void slice5_shouldListInventoryBlockShadowItAndSumInternalStock() {
        ResponseEntity<List<InventoryResponse>> invResp =
                restTemplate.exchange(
                        "/api/inventory",
                        HttpMethod.GET,
                        authEntity(),
                        new ParameterizedTypeReference<>() {});
        assertThat(invResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(invResp.getBody()).isNotEmpty();

        // Shadow IT
        ResponseEntity<OrderResponse> shadow =
                postOrder(
                        "e2e-shadow-" + UUID.randomUUID(),
                        new CreateOrderRequest(
                                "user-s5",
                                "TI",
                                "trello gratuito",
                                1,
                                null,
                                null,
                                "kanban",
                                0,
                                0,
                                BigDecimal.ZERO));
        assertThat(shadow.getBody()).isNotNull();
        assertThat(shadow.getBody().status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(shadow.getBody().ruleTriggered()).isEqualTo("SHADOW_IT_UNSANCTIONED_TOOL");
        assertThat(shadow.getBody().rejectionReason()).contains("jira software");

        // Internal stock sum (2 + 2 >= 3)
        ResponseEntity<OrderResponse> stock =
                postOrder(
                        "e2e-hdmi-" + UUID.randomUUID(),
                        new CreateOrderRequest(
                                "user-s5",
                                "TI",
                                "cabo HDMI",
                                3,
                                null,
                                null,
                                "cabos",
                                0,
                                0,
                                BigDecimal.ZERO));
        assertThat(stock.getBody()).isNotNull();
        assertThat(stock.getBody().status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(stock.getBody().ruleTriggered())
                .isEqualTo("INTERNAL_STOCK_OR_LICENSE_AVAILABLE");
    }

    @Test
    void slice6_shouldFilterUncertifiedInfosecSupplierAndComputeAnnualTcv() {
        String requester = "crm-user-" + UUID.randomUUID();
        ResponseEntity<OrderResponse> resp =
                postOrder(
                        "e2e-crm-" + UUID.randomUUID(),
                        new CreateOrderRequest(
                                requester,
                                "TI",
                                "crm corporativo",
                                1,
                                null,
                                null,
                                "crm",
                                0,
                                0,
                                BigDecimal.ZERO));

        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(resp.getBody()).isNotNull();
        assertThat(resp.getBody().status()).isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(resp.getBody().expenseType()).isEqualTo(ExpenseType.OPEX);
        // Cheapest compliant is TechCorp Brasil (120.00/mo * 12 = 1440.00), skipping CheapSaaS
        // Uncert (80.00/mo)
        assertThat(resp.getBody().totalAmount()).isEqualByComparingTo("1440.00");
    }
}
