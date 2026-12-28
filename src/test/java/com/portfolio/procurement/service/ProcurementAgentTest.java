package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.agent.CostTracker;
import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

class ProcurementAgentTest {

    @Test
    void shouldReplayExistingOrderWithoutInvokingLlm() {
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        ChatClient chatClient = mock(ChatClient.class);
        when(builder.build()).thenReturn(chatClient);

        PurchaseOrderRepository orderRepo = mock(PurchaseOrderRepository.class);
        IdempotencyService idempotencyService = mock(IdempotencyService.class);

        PurchaseOrder po =
                new PurchaseOrder(
                        "key-replay",
                        "gui",
                        "TI",
                        1L,
                        "mouse sem fio",
                        1,
                        null,
                        1L,
                        new BigDecimal("150.00"),
                        new BigDecimal("150.00"),
                        ExpenseType.OPEX,
                        OrderStatus.APPROVED,
                        "AUTO_APPROVAL_UP_TO_500",
                        null,
                        OffsetDateTime.now(ZoneOffset.UTC));

        when(idempotencyService.computeAgentHash("gui", "TI", "1 mouse")).thenReturn("hash-replay");
        when(idempotencyService.findAndValidate("key-replay", "hash-replay"))
                .thenReturn(
                        Optional.of(
                                new IdempotencyKeyRecord("key-replay", "hash-replay", 42L, 201)));
        when(orderRepo.findById(42L)).thenReturn(Optional.of(po));

        ProcurementAgent agent =
                new ProcurementAgent(
                        builder,
                        mock(ProcurementTools.class),
                        new CostTracker(),
                        mock(AuditService.class),
                        orderRepo,
                        idempotencyService,
                        new ObjectMapper());

        AgentOrderResponse response = agent.handleRequest("key-replay", "gui", "1 mouse");

        assertThat(response.status()).isEqualTo(OrderStatus.APPROVED);
        assertThat(response.totalAmount()).isEqualByComparingTo("150.00");
        assertThat(response.expenseType()).isEqualTo(ExpenseType.OPEX);
        assertThat(response.promptTokens()).isZero();
        verify(chatClient, never()).prompt();
    }

    @Test
    void shouldFallbackSafelyWhenCorruptReplayPayloadHasCrLfInIdempotencyKey() {
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        ChatClient chatClient = mock(ChatClient.class);
        when(builder.build()).thenReturn(chatClient);

        PurchaseOrderRepository orderRepo = mock(PurchaseOrderRepository.class);
        IdempotencyService idempotencyService = mock(IdempotencyService.class);
        String dirtyKey = "key\r\nforged=log";

        when(idempotencyService.computeAgentHash("gui", "TI", "1 mouse")).thenReturn("hash-bad");
        when(idempotencyService.findAndValidate(dirtyKey, "hash-bad"))
                .thenReturn(
                        Optional.of(
                                new IdempotencyKeyRecord(
                                        dirtyKey, "hash-bad", null, 200, "{invalid-json")));

        ProcurementAgent agent =
                new ProcurementAgent(
                        builder,
                        mock(ProcurementTools.class),
                        new CostTracker(),
                        mock(AuditService.class),
                        orderRepo,
                        idempotencyService,
                        new ObjectMapper());

        AgentOrderResponse response = agent.handleRequest(dirtyKey, "gui", "1 mouse");

        assertThat(response.status()).isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
        assertThat(response.ruleTriggered()).isEqualTo("IDEMPOTENT_REPLAY");
        verify(chatClient, never()).prompt();
    }
}
