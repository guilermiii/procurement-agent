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
import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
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

    @Test
    void shouldTriggerInternalInventoryFallbackWhenLlmSkipsToolCallForAvailablePool() {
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
        InternalInventoryRepository inventoryRepo = mock(InternalInventoryRepository.class);
        OrderService orderService = mock(OrderService.class);
        AuditService auditService = mock(AuditService.class);

        CatalogItem jira =
                new CatalogItem(
                        "jira software",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true);
        InternalInventory pool =
                new InternalInventory(
                        10L, "project_management", InventoryType.SAAS_LICENSE_POOL, 5, "POOL-JIRA");
        PurchaseOrder rejectedPo =
                new PurchaseOrder(
                        "key-inv",
                        "gui",
                        "TI",
                        10L,
                        "jira software",
                        1,
                        null,
                        null,
                        BigDecimal.ZERO,
                        BigDecimal.ZERO,
                        null,
                        OrderStatus.REJECTED,
                        "INTERNAL_STOCK_OR_LICENSE_AVAILABLE",
                        "Saldo interno disponivel (5 unid.) para alocacao via Service Desk/ITAM. Fontes: POOL-JIRA",
                        OffsetDateTime.now(ZoneOffset.UTC));

        String msg = "Comprar 1 licenca de jira software para o departamento TI.";
        when(idempotencyService.computeAgentHash("gui", "TI", msg)).thenReturn("hash-inv");
        when(idempotencyService.findAndValidate("key-inv", "hash-inv"))
                .thenReturn(Optional.empty());
        when(orderRepo.findByIdempotencyKey("key-inv")).thenReturn(Optional.empty());
        when(catalogRepo.findAll()).thenReturn(List.of(jira));
        when(inventoryRepo.findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
                        "project_management", InventoryType.SAAS_LICENSE_POOL, 0))
                .thenReturn(List.of(pool));
        when(orderService.createOrder(eq("key-inv"), any(CreateOrderRequest.class), eq("hash-inv")))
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
                        inventoryRepo,
                        orderService,
                        new ObjectMapper());

        AgentOrderResponse response = agent.handleRequest("key-inv", "gui", "TI", msg);

        ArgumentCaptor<CreateOrderRequest> captor =
                ArgumentCaptor.forClass(CreateOrderRequest.class);
        verify(orderService).createOrder(eq("key-inv"), captor.capture(), eq("hash-inv"));
        assertThat(captor.getValue().itemName()).isEqualTo("jira software");
        assertThat(captor.getValue().quantity()).isEqualTo(1);
        assertThat(response.status()).isEqualTo(OrderStatus.REJECTED);
        assertThat(response.ruleTriggered()).isEqualTo("INTERNAL_STOCK_OR_LICENSE_AVAILABLE");
        verify(auditService)
                .record(
                        any(),
                        eq("gui"),
                        any(),
                        eq("AGENT_TELEMETRY"),
                        eq("INTERNAL_STOCK_OR_LICENSE_AVAILABLE"),
                        any(),
                        anyInt(),
                        anyInt(),
                        any(BigDecimal.class));
    }

    @Test
    void shouldNotTriggerInternalInventoryFallbackWhenRequestedQuantityExceedsPool() {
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
        InternalInventoryRepository inventoryRepo = mock(InternalInventoryRepository.class);
        OrderService orderService = mock(OrderService.class);

        CatalogItem jira =
                new CatalogItem(
                        "jira software",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true);
        InternalInventory pool =
                new InternalInventory(
                        10L, "project_management", InventoryType.SAAS_LICENSE_POOL, 5, "POOL-JIRA");

        String msg = "Comprar 10 licencas de jira software para o departamento TI.";
        when(idempotencyService.computeAgentHash("gui", "TI", msg)).thenReturn("hash-inv-big");
        when(idempotencyService.findAndValidate("key-inv-big", "hash-inv-big"))
                .thenReturn(Optional.empty());
        when(orderRepo.findByIdempotencyKey("key-inv-big")).thenReturn(Optional.empty());
        when(catalogRepo.findAll()).thenReturn(List.of(jira));
        when(inventoryRepo.findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
                        "project_management", InventoryType.SAAS_LICENSE_POOL, 0))
                .thenReturn(List.of(pool));

        ProcurementAgent agent =
                new ProcurementAgent(
                        builder,
                        mock(ProcurementTools.class),
                        new CostTracker(),
                        mock(AuditService.class),
                        orderRepo,
                        idempotencyService,
                        catalogRepo,
                        inventoryRepo,
                        orderService,
                        new ObjectMapper());

        AgentOrderResponse response = agent.handleRequest("key-inv-big", "gui", "TI", msg);

        assertThat(response.status()).isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
        verify(orderService, never()).createOrder(anyString(), any(), any());
    }

    @Test
    void shouldNotTriggerInternalInventoryFallbackWithoutExplicitQuantityOrOutsideTi() {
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
        InternalInventoryRepository inventoryRepo = mock(InternalInventoryRepository.class);
        OrderService orderService = mock(OrderService.class);

        CatalogItem jira =
                new CatalogItem(
                        "jira software",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true);
        InternalInventory pool =
                new InternalInventory(
                        10L, "project_management", InventoryType.SAAS_LICENSE_POOL, 5, "POOL-JIRA");

        when(catalogRepo.findAll()).thenReturn(List.of(jira));
        when(inventoryRepo.findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
                        "project_management", InventoryType.SAAS_LICENSE_POOL, 0))
                .thenReturn(List.of(pool));

        String ambMsg = "Preciso de algumas licencas de jira software para o time.";
        when(idempotencyService.computeAgentHash("gui", "TI", ambMsg)).thenReturn("hash-amb");
        when(idempotencyService.findAndValidate("key-amb", "hash-amb"))
                .thenReturn(Optional.empty());
        when(orderRepo.findByIdempotencyKey("key-amb")).thenReturn(Optional.empty());

        String nonTiMsg = "Comprar 1 licenca de jira software para o setor Financeiro.";
        when(idempotencyService.computeAgentHash("gui", "Financeiro", nonTiMsg))
                .thenReturn("hash-nonti");
        when(idempotencyService.findAndValidate("key-nonti", "hash-nonti"))
                .thenReturn(Optional.empty());
        when(orderRepo.findByIdempotencyKey("key-nonti")).thenReturn(Optional.empty());

        ProcurementAgent agent =
                new ProcurementAgent(
                        builder,
                        mock(ProcurementTools.class),
                        new CostTracker(),
                        mock(AuditService.class),
                        orderRepo,
                        idempotencyService,
                        catalogRepo,
                        inventoryRepo,
                        orderService,
                        new ObjectMapper());

        AgentOrderResponse r1 = agent.handleRequest("key-amb", "gui", "TI", ambMsg);
        AgentOrderResponse r2 = agent.handleRequest("key-nonti", "gui", "Financeiro", nonTiMsg);

        assertThat(r1.status()).isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
        assertThat(r2.status()).isEqualTo(OrderStatus.NEEDS_CLARIFICATION);
        verify(orderService, never()).createOrder(anyString(), any(), any());
    }
}
