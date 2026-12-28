package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.agent.CostTracker;
import com.portfolio.procurement.agent.ProcurementAgent;
import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.dto.AgentOrderResponse;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.IdempotencyKeyRecord;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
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

    @Test
    void shouldUseEffectiveDepartmentAndRequestHashInShadowItFallbackAndRecordTelemetry() {
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec reqSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(builder.build()).thenReturn(chatClient);
        when(chatClient.prompt()).thenReturn(reqSpec);
        when(reqSpec.system(anyString())).thenReturn(reqSpec);
        when(reqSpec.user(anyString())).thenReturn(reqSpec);
        when(reqSpec.tools(any(Object.class))).thenReturn(reqSpec);
        when(reqSpec.toolContext(any())).thenReturn(reqSpec);
        when(reqSpec.call()).thenReturn(callSpec);
        when(callSpec.chatResponse()).thenReturn(null);

        PurchaseOrderRepository orderRepo = mock(PurchaseOrderRepository.class);
        IdempotencyService idempotencyService = mock(IdempotencyService.class);
        CatalogItemRepository catalogRepo = mock(CatalogItemRepository.class);
        OrderService orderService = mock(OrderService.class);
        AuditService auditService = mock(AuditService.class);

        CatalogItem trello =
                new CatalogItem(
                        "Trello",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        false);
        PurchaseOrder rejectedPo =
                new PurchaseOrder(
                        "key-shadow",
                        "gui",
                        "TI",
                        "Trello",
                        1,
                        null,
                        BigDecimal.ZERO,
                        OrderStatus.REJECTED,
                        "Shadow IT");

        when(idempotencyService.computeAgentHash("gui", "TI", "Quero Trello para o time"))
                .thenReturn("hash-shadow");
        when(idempotencyService.findAndValidate("key-shadow", "hash-shadow"))
                .thenReturn(Optional.empty());
        when(orderRepo.findByIdempotencyKey("key-shadow")).thenReturn(Optional.empty());
        when(catalogRepo.findAll()).thenReturn(List.of(trello));
        when(orderService.createOrder(
                        eq("key-shadow"), any(CreateOrderRequest.class), eq("hash-shadow")))
                .thenReturn(new OrderService.CreateOrderResult(rejectedPo, true));

        ProcurementAgent agent =
                new ProcurementAgent(
                        builder,
                        mock(ProcurementTools.class),
                        new CostTracker(),
                        auditService,
                        orderRepo,
                        idempotencyService,
                        catalogRepo,
                        orderService,
                        new ObjectMapper());

        AgentOrderResponse response =
                agent.handleRequest("key-shadow", "gui", "   ", "Quero Trello para o time");

        ArgumentCaptor<CreateOrderRequest> captor =
                ArgumentCaptor.forClass(CreateOrderRequest.class);
        verify(orderService).createOrder(eq("key-shadow"), captor.capture(), eq("hash-shadow"));
        assertThat(captor.getValue().department()).isEqualTo("TI");
        assertThat(response.status()).isEqualTo(OrderStatus.REJECTED);
        verify(auditService)
                .record(
                        any(),
                        eq("gui"),
                        any(),
                        eq("AGENT_TELEMETRY"),
                        anyString(),
                        any(),
                        anyInt(),
                        anyInt(),
                        any(BigDecimal.class));
    }

    @Test
    void shouldNotTriggerShadowItFallbackOnPartialSubstringMatch() {
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec reqSpec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(builder.build()).thenReturn(chatClient);
        when(chatClient.prompt()).thenReturn(reqSpec);
        when(reqSpec.system(anyString())).thenReturn(reqSpec);
        when(reqSpec.user(anyString())).thenReturn(reqSpec);
        when(reqSpec.tools(any(Object.class))).thenReturn(reqSpec);
        when(reqSpec.toolContext(any())).thenReturn(reqSpec);
        when(reqSpec.call()).thenReturn(callSpec);
        when(callSpec.chatResponse()).thenReturn(null);

        PurchaseOrderRepository orderRepo = mock(PurchaseOrderRepository.class);
        IdempotencyService idempotencyService = mock(IdempotencyService.class);
        CatalogItemRepository catalogRepo = mock(CatalogItemRepository.class);
        OrderService orderService = mock(OrderService.class);

        CatalogItem trello =
                new CatalogItem(
                        "Trello",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        false);

        when(idempotencyService.computeAgentHash("gui", "TI", "Preciso de antrello novo"))
                .thenReturn("hash-sub");
        when(idempotencyService.findAndValidate("key-sub", "hash-sub"))
                .thenReturn(Optional.empty());
        when(orderRepo.findByIdempotencyKey("key-sub")).thenReturn(Optional.empty());
        when(catalogRepo.findAll()).thenReturn(List.of(trello));

        ProcurementAgent agent =
                new ProcurementAgent(
                        builder,
                        mock(ProcurementTools.class),
                        new CostTracker(),
                        mock(AuditService.class),
                        orderRepo,
                        idempotencyService,
                        catalogRepo,
                        orderService,
                        new ObjectMapper());

        AgentOrderResponse response =
                agent.handleRequest("key-sub", "gui", "TI", "Preciso de antrello novo");

        assertThat(response.status()).isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
        verify(orderService, never()).createOrder(anyString(), any(), any());
    }
}
