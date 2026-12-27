package com.portfolio.procurement.service;

import com.portfolio.procurement.agent.CostTracker;
import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProcurementAgentTest {

    private ProcurementAgent createAgent() {
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        when(builder.build()).thenReturn(mock(ChatClient.class));
        return new ProcurementAgent(
                builder,
                mock(ProcurementTools.class),
                new CostTracker(),
                mock(AuditService.class),
                mock(PurchaseOrderRepository.class));
    }

    @Test
    void shouldParseExplicitStatusFieldInsteadOfSubstringMatch() {
        ProcurementAgent agent = createAgent();

        assertThat(agent.inferStatus("status: REJECTED\njustificativa: nao foi APPROVED pois excedeu o limite."))
                .isEqualTo(OrderStatus.REJECTED);
        assertThat(agent.inferStatus("status: `PENDING_APPROVAL`\njustificativa: acima de R$ 500."))
                .isEqualTo(OrderStatus.PENDING_APPROVAL);
        assertThat(agent.inferStatus("status: APPROVED\njustificativa: dentro da alcada."))
                .isEqualTo(OrderStatus.APPROVED);
        assertThat(agent.inferStatus("- **status:** `REJECTED`\n- **justificativa:** excedeu limite."))
                .isEqualTo(OrderStatus.REJECTED);
        assertThat(agent.inferStatus("- **status**: `REJECTED`\n- **justificativa:** setor Financeiro."))
                .isEqualTo(OrderStatus.REJECTED);
        assertThat(agent.inferStatus("- `status`: `REJECTED`\n- `justificativa`: fornecedor bloqueado."))
                .isEqualTo(OrderStatus.REJECTED);
        assertThat(agent.inferStatus("**status:** `NEEDS_CLARIFICATION`\n\n**justificativa:** faltam dados."))
                .isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
        assertThat(agent.inferStatus("Preciso de mais detalhes sobre a quantidade."))
                .isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
    }
}
