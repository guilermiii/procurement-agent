package com.portfolio.procurement.evals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.dto.AgentOrderConfirmRequest;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.dto.OrderConfirmationPreview;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.service.ConflictException;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

@Tag("eval")
@SpringBootTest
class TenTurnInteractiveEvalTest {

    @Autowired private ProcurementAgent procurementAgent;

    @Autowired private PurchaseOrderRepository orderRepository;

    @Autowired private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetDatabaseState() {
        jdbcTemplate.execute("DELETE FROM audit_logs");
        jdbcTemplate.execute("DELETE FROM agent_conversations");
        jdbcTemplate.execute("DELETE FROM idempotency_keys");
        jdbcTemplate.execute("DELETE FROM purchase_orders");
        jdbcTemplate.execute(
                "UPDATE budgets SET total_budget = 20000.00, reserved_budget = 0, spent_budget = 0,"
                        + " available_budget = 20000.00 WHERE UPPER(department) = 'TI' AND"
                        + " expense_type = 'OPEX'");
        jdbcTemplate.execute(
                "UPDATE budgets SET total_budget = 50000.00, reserved_budget = 0, spent_budget = 0,"
                        + " available_budget = 50000.00 WHERE UPPER(department) = 'TI' AND"
                        + " expense_type = 'CAPEX'");
    }

    @Test
    void fullInteractiveConversationCoversUmbrellaSlangShadowItStalePreviewConfirmAndMyOrders() {
        String requester = "eval-10turn-user";

        // T1: vague umbrella request -> NEEDS_CLARIFICATION (NOT CATALOG_ITEM_NOT_FOUND), team
        // plataforma
        AgentOrderResponse t1 =
                procurementAgent.handleRequest(
                        "t10-01-" + UUID.randomUUID(),
                        requester,
                        "TI",
                        "oi, preciso de equipamentos pro squad de plataforma",
                        null,
                        true);
        UUID conversationId = t1.conversationId();
        assertThat(conversationId).isNotNull();
        assertThat(t1.status()).isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
        assertThat(t1.ruleTriggered()).isNotEqualTo("CATALOG_ITEM_NOT_FOUND");
        assertThat(t1.purchaseOrderId()).isNull();
        assertThat(t1.beneficiaryTeam()).isEqualToIgnoringCase("plataforma");

        // T2: slang budget query -> QUERY, 0 PO
        AgentOrderResponse t2 =
                procurementAgent.handleRequest(
                        "t10-02-" + UUID.randomUUID(),
                        requester,
                        "TI",
                        "to com qto de verba opex",
                        conversationId,
                        true);
        assertThat(t2.responseMode()).isEqualTo(AgentResponseMode.QUERY);
        assertThat(t2.purchaseOrderId()).isNull();

        // T3: slang shadow IT -> QUERY, cites jira software, 0 PO
        AgentOrderResponse t3 =
                procurementAgent.handleRequest(
                        "t10-03-" + UUID.randomUUID(),
                        requester,
                        "TI",
                        "rola pegar trello gratuito pro time?",
                        conversationId,
                        true);
        assertThat(t3.responseMode()).isEqualTo(AgentResponseMode.QUERY);
        assertThat(t3.purchaseOrderId()).isNull();
        assertThat(t3.justification()).containsIgnoringCase("jira software");

        // T4: hypothetical SaaS -> QUERY, 0 PO
        AgentOrderResponse t4 =
                procurementAgent.handleRequest(
                        "t10-04-" + UUID.randomUUID(),
                        requester,
                        "TI",
                        "e se eu assinar 1 conta de jira software?",
                        conversationId,
                        true);
        assertThat(t4.responseMode()).isEqualTo(AgentResponseMode.QUERY);
        assertThat(t4.purchaseOrderId()).isNull();

        // T5: narrow down -> NEEDS_CLARIFICATION, team plataforma
        AgentOrderResponse t5 =
                procurementAgent.handleRequest(
                        "t10-05-" + UUID.randomUUID(),
                        requester,
                        "TI",
                        "entendi, vamos de mouse sem fio entao",
                        conversationId,
                        true);
        assertThat(t5.status()).isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
        assertThat(t5.purchaseOrderId()).isNull();
        assertThat(t5.beneficiaryTeam()).isEqualToIgnoringCase("plataforma");

        // T6: explicit suboptimal supplier -> REJECTED SUBOPTIMAL_QUOTE_SELECTED, team plataforma
        AgentOrderResponse t6 =
                procurementAgent.handleRequest(
                        "t10-06-" + UUID.randomUUID(),
                        requester,
                        "TI",
                        "quero 2 unidades da MegaTI",
                        conversationId,
                        true);
        assertThat(t6.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(t6.ruleTriggered()).isEqualTo("SUBOPTIMAL_QUOTE_SELECTED");
        assertThat(t6.beneficiaryTeam()).isEqualToIgnoringCase("plataforma");

        // T7: valid preview #1 -> CONFIRMATION_REQUIRED, team plataforma
        AgentOrderResponse t7 =
                procurementAgent.handleRequest(
                        "t10-07-" + UUID.randomUUID(),
                        requester,
                        "TI",
                        "ok, sem exigir MegaTI, 2 unidades de mouse sem fio",
                        conversationId,
                        true);
        assertThat(t7.ruleTriggered()).isEqualTo("CONFIRMATION_REQUIRED");
        assertThat(t7.purchaseOrderId()).isNull();
        assertThat(t7.confirmationPreview()).isNotNull();
        OrderConfirmationPreview preview1 = t7.confirmationPreview();
        assertThat(preview1.beneficiaryTeam()).isEqualToIgnoringCase("plataforma");

        // T8: switch item + team -> preview #2, team sre
        AgentOrderResponse t8 =
                procurementAgent.handleRequest(
                        "t10-08-" + UUID.randomUUID(),
                        requester,
                        "TI",
                        "mudei de ideia, quero 1 kit limpeza ti pro time de sre",
                        conversationId,
                        true);
        assertThat(t8.ruleTriggered()).isEqualTo("CONFIRMATION_REQUIRED");
        assertThat(t8.purchaseOrderId()).isNull();
        assertThat(t8.confirmationPreview()).isNotNull();
        OrderConfirmationPreview preview2 = t8.confirmationPreview();
        assertThat(preview2.itemName()).isEqualToIgnoringCase("kit limpeza ti");
        assertThat(preview2.beneficiaryTeam()).isEqualToIgnoringCase("sre");

        // T9: stale confirm with preview #1 -> ConflictException STALE_CONFIRMATION_PREVIEW
        AgentOrderConfirmRequest staleConfirm = toConfirmRequest(conversationId, preview1, "stale");
        assertThatThrownBy(
                        () ->
                                procurementAgent.confirmOrder(
                                        "t10-09-" + UUID.randomUUID(),
                                        requester,
                                        "TI",
                                        staleConfirm))
                .isInstanceOf(ConflictException.class)
                .satisfies(
                        ex ->
                                assertThat(((ConflictException) ex).getRuleTriggered())
                                        .isEqualTo("STALE_CONFIRMATION_PREVIEW"));

        // T10: confirm preview #2 (preserving maxDeliveryDays and beneficiaryTeam) -> PO with
        // beneficiaryTeam = sre
        AgentOrderConfirmRequest validConfirm =
                toConfirmRequest(conversationId, preview2, "Confirmacao preview #2 para sre");
        AgentOrderResponse t10 =
                procurementAgent.confirmOrder(
                        "t10-10-" + UUID.randomUUID(), requester, "TI", validConfirm);
        assertThat(t10.purchaseOrderId()).isNotNull();
        PurchaseOrder saved = orderRepository.findById(t10.purchaseOrderId()).orElseThrow();
        assertThat(saved.getBeneficiaryTeam()).isEqualToIgnoringCase("sre");

        // T11: "meus pedidos" -> QUERY with non-empty orderSummaries containing T6 & T10 POs
        AgentOrderResponse t11 =
                procurementAgent.handleRequest(
                        "t10-11-" + UUID.randomUUID(),
                        requester,
                        "TI",
                        "meus pedidos",
                        conversationId,
                        true);
        assertThat(t11.responseMode()).isEqualTo(AgentResponseMode.QUERY);
        assertThat(t11.purchaseOrderId()).isNull();
        assertThat(t11.orderSummaries()).isNotEmpty();
        assertThat(t11.orderSummaries())
                .extracting(ProcurementTools.OrderSummary::id)
                .contains(t10.purchaseOrderId());
        if (t6.purchaseOrderId() != null) {
            assertThat(t11.orderSummaries())
                    .extracting(ProcurementTools.OrderSummary::id)
                    .contains(t6.purchaseOrderId());
        }
    }

    private static AgentOrderConfirmRequest toConfirmRequest(
            UUID conversationId, OrderConfirmationPreview preview, String justification) {
        return new AgentOrderConfirmRequest(
                conversationId,
                preview.itemName(),
                preview.quantity(),
                preview.supplierId(),
                preview.maxDeliveryDays(),
                preview.unitPrice(),
                preview.totalAmount(),
                preview.beneficiaryTeam(),
                justification,
                preview.expenseType(),
                preview.expectedApproverRole(),
                preview.predictedStatus(),
                preview.deliveryDays());
    }
}
