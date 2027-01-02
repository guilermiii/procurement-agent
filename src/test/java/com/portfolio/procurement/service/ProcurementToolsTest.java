package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.agent.tools.TurnContextCollector;
import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateOrderRequest;
import com.portfolio.procurement.model.AgentResponseMode;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.InventoryType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.OrderStatus;
import com.portfolio.procurement.model.PurchaseOrder;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.BudgetRepository;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.PurchaseOrderRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.domain.PageRequest;

@ExtendWith(MockitoExtension.class)
class ProcurementToolsTest {

    @Mock private QuoteRepository quoteRepository;
    @Mock private BudgetRepository budgetRepository;
    @Mock private CatalogItemRepository catalogItemRepository;
    @Mock private InternalInventoryRepository inventoryRepository;
    @Mock private PurchaseOrderRepository orderRepository;
    @Mock private CatalogLookupService catalogLookupService;
    @Mock private OrderService orderService;

    private ProcurementTools procurementTools;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-27T12:00:00Z"), ZoneOffset.UTC);
        procurementTools =
                new ProcurementTools(
                        quoteRepository,
                        budgetRepository,
                        catalogItemRepository,
                        inventoryRepository,
                        orderRepository,
                        catalogLookupService,
                        orderService,
                        new PolicyService(),
                        fixedClock);
    }

    private void setId(Object entity, Long id) {
        try {
            Field f = entity.getClass().getDeclaredField("id");
            f.setAccessible(true);
            f.set(entity, id);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void shouldListAllActiveQuotesSortedByInfosecValidityAndTcv() {
        Supplier uncert = new Supplier("CheapUncert", SupplierStatus.ACTIVE, false, null, false);
        setId(uncert, 1L);
        Supplier cert =
                new Supplier(
                        "SecureCorp", SupplierStatus.ACTIVE, true, LocalDate.of(2027, 1, 1), true);
        setId(cert, 2L);

        CatalogItem item =
                new CatalogItem(
                        "crm corporativo",
                        ItemCategory.SAAS,
                        "crm",
                        BillingCycle.MONTHLY,
                        DataClassification.RESTRICTED_PII,
                        true);
        Quote q1 = new Quote(uncert, item, "crm corporativo", new BigDecimal("80.00"), 1);
        Quote q2 = new Quote(cert, item, "crm corporativo", new BigDecimal("150.00"), 2);

        when(quoteRepository.findActiveQuotesByItemName("crm corporativo", SupplierStatus.ACTIVE))
                .thenReturn(List.of(q1, q2));

        var result =
                procurementTools.listQuotesForItem(
                        "crm corporativo",
                        new ToolContext(Map.of(ProcurementTools.CTX_PRIVILEGED_READ, true)));

        assertThat(result).hasSize(2);
        assertThat(result.getFirst().supplierName()).isEqualTo("SecureCorp");
        assertThat(result.getFirst().infosecValid()).isTrue();
        assertThat(result.getFirst().computedUnitAnnualTcv()).isEqualByComparingTo("1800.00");
        assertThat(result.get(1).supplierName()).isEqualTo("CheapUncert");
        assertThat(result.get(1).infosecValid()).isFalse();
    }

    @Test
    void shouldResolveQuotesViaFlexibleSearchWhenSingleHighConfidenceCandidateExists() {
        Supplier cert =
                new Supplier(
                        "Dell Brasil", SupplierStatus.ACTIVE, true, LocalDate.of(2027, 1, 1), true);
        setId(cert, 2L);
        CatalogItem monitor =
                new CatalogItem(
                        "monitor 27 polegadas",
                        ItemCategory.HARDWARE,
                        "hardware_monitor",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(monitor, 10L);
        CatalogLookupResponse lookup =
                new CatalogLookupResponse(
                        10L,
                        "monitor 27 polegadas",
                        ItemCategory.HARDWARE,
                        "hardware_monitor",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true,
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        0,
                        1L);
        Quote q = new Quote(cert, monitor, "monitor 27 polegadas", new BigDecimal("1800.00"), 3);

        when(quoteRepository.findActiveQuotesByItemName("monitores", SupplierStatus.ACTIVE))
                .thenReturn(List.of());
        when(catalogLookupService.searchCatalogScored("monitores", 5))
                .thenReturn(List.of(new CatalogLookupService.ScoredCatalogMatch(lookup, 70)));
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(10L, SupplierStatus.ACTIVE))
                .thenReturn(List.of(q));

        var result =
                procurementTools.listQuotesForItem(
                        "monitores",
                        new ToolContext(Map.of(ProcurementTools.CTX_PRIVILEGED_READ, true)));

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().itemName()).isEqualTo("monitor 27 polegadas");
    }

    @Test
    void shouldCheckInternalInventoryAndCatalogWithShadowItAlternatives() {
        CatalogItem unsanctioned =
                new CatalogItem(
                        "trello gratuito",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        false);
        setId(unsanctioned, 1L);
        CatalogItem alt =
                new CatalogItem(
                        "jira software",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true);

        when(catalogItemRepository.findByNormalizedItemName("trello gratuito"))
                .thenReturn(Optional.of(unsanctioned));
        when(catalogItemRepository.findByCapabilityKeyAndSanctionedTrueOrderByItemNameAsc(
                        "project_management"))
                .thenReturn(List.of(alt));

        TurnContextCollector collector = new TurnContextCollector();
        ToolContext ctx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                collector,
                                ProcurementTools.CTX_PRIVILEGED_READ,
                                true));

        var summary = procurementTools.checkInternalInventoryAndCatalog("trello gratuito", ctx);

        assertThat(summary.found()).isTrue();
        assertThat(summary.sanctioned()).isFalse();
        assertThat(summary.sanctionedAlternatives()).containsExactly("jira software");
        assertThat(summary.totalAvailableInternalQuantity()).isZero();
        assertThat(summary.sourceReferences()).isEmpty();
    }

    @Test
    void shouldFallbackToUniqueHighConfidenceMatchOrReturnSuggestionsInInventoryTool() {
        CatalogItem monitor =
                new CatalogItem(
                        "monitor 27 polegadas",
                        ItemCategory.HARDWARE,
                        "hardware_monitor",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true);
        setId(monitor, 11L);
        CatalogLookupResponse monitorDto =
                new CatalogLookupResponse(
                        11L,
                        "monitor 27 polegadas",
                        ItemCategory.HARDWARE,
                        "hardware_monitor",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true,
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        0,
                        3L);

        when(catalogItemRepository.findByNormalizedItemName("monitores"))
                .thenReturn(Optional.empty());
        when(catalogLookupService.searchCatalogScored("monitores", 5))
                .thenReturn(List.of(new CatalogLookupService.ScoredCatalogMatch(monitorDto, 70)));
        when(catalogItemRepository.findById(11L)).thenReturn(Optional.of(monitor));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        11L, InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of());

        TurnContextCollector collector = new TurnContextCollector();
        ToolContext ctx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                collector,
                                ProcurementTools.CTX_PRIVILEGED_READ,
                                true));

        var found = procurementTools.checkInternalInventoryAndCatalog("monitores", ctx);
        assertThat(found.found()).isTrue();
        assertThat(found.itemName()).isEqualTo("monitor 27 polegadas");
        assertThat(collector.catalogOptions()).hasSize(1);

        // Missing item returns found=false and suggestions (no 404)
        CatalogLookupResponse suggested =
                new CatalogLookupResponse(
                        99L,
                        "jira software",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true,
                        new BigDecimal("90.00"),
                        ExpenseType.OPEX,
                        5,
                        3L);
        when(catalogItemRepository.findByNormalizedItemName("windows-server"))
                .thenReturn(Optional.empty());
        when(catalogLookupService.searchCatalogScored("windows-server", 5))
                .thenReturn(List.of(new CatalogLookupService.ScoredCatalogMatch(suggested, 50)));

        var missing = procurementTools.checkInternalInventoryAndCatalog("windows-server", ctx);
        assertThat(missing.found()).isFalse();
        assertThat(missing.suggestedItems()).containsExactly(suggested);
    }

    @Test
    void shouldSearchCatalogWithCapAndSimilarSoftwareWhenNotFound() {
        CatalogLookupResponse monitor =
                new CatalogLookupResponse(
                        1L,
                        "monitor 27 polegadas",
                        ItemCategory.HARDWARE,
                        "hardware_monitor",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true,
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        0,
                        3L);
        CatalogLookupResponse jira =
                new CatalogLookupResponse(
                        2L,
                        "jira software",
                        ItemCategory.SAAS,
                        "project_management",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true,
                        new BigDecimal("90.00"),
                        ExpenseType.OPEX,
                        5,
                        3L);

        when(catalogLookupService.normalizeSearchTerm("monitores")).thenReturn("monitor");
        when(catalogLookupService.searchCatalogScored("monitores", 10))
                .thenReturn(List.of(new CatalogLookupService.ScoredCatalogMatch(monitor, 70)));

        TurnContextCollector collector = new TurnContextCollector();
        ToolContext ctx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                collector,
                                ProcurementTools.CTX_PRIVILEGED_READ,
                                true));

        var hit = procurementTools.searchCatalog("monitores", 99, ctx);
        assertThat(hit.found()).isTrue();
        assertThat(hit.normalizedQuery()).isEqualTo("monitor");
        assertThat(hit.matches()).containsExactly(monitor);
        assertThat(hit.similarSoftwareItems()).isEmpty();
        assertThat(collector.catalogOptions()).containsExactly(monitor);

        when(catalogLookupService.normalizeSearchTerm("licencas de windows-server"))
                .thenReturn("windows server");
        when(catalogLookupService.searchCatalogScored("licencas de windows-server", 5))
                .thenReturn(List.of());
        when(catalogLookupService.findSanctionedByCategory(ItemCategory.SAAS, 3))
                .thenReturn(List.of(jira));

        var miss = procurementTools.searchCatalog("licencas de windows-server", null, ctx);
        assertThat(miss.found()).isFalse();
        assertThat(miss.normalizedQuery()).isEqualTo("windows server");
        assertThat(miss.matches()).isEmpty();
        assertThat(miss.similarSoftwareItems()).containsExactly(jira);
        assertThat(collector.catalogOptions()).containsExactly(monitor);
        assertThat(collector.isUncatalogedItemNotFound()).isTrue();

        // Calling checkInternalInventoryAndCatalog for a similar alternative populates
        // catalogOptions without clearing uncatalogedItemNotFound.
        CatalogItem jiraEntity =
                new CatalogItem(
                        "Jira",
                        ItemCategory.SAAS,
                        "project_tracking",
                        BillingCycle.ANNUAL,
                        DataClassification.CONFIDENTIAL,
                        true);
        when(catalogItemRepository.findByNormalizedItemName("Jira"))
                .thenReturn(Optional.of(jiraEntity));
        procurementTools.checkInternalInventoryAndCatalog("Jira", ctx);
        assertThat(collector.isUncatalogedItemNotFound()).isTrue();

        // A subsequent successful searchCatalog call clears uncatalogedItemNotFound.
        var secondHit = procurementTools.searchCatalog("monitores", 10, ctx);
        assertThat(secondHit.found()).isTrue();
        assertThat(collector.isUncatalogedItemNotFound()).isFalse();
    }

    @Test
    void shouldReturnDepartmentBudgetsOnlyFromToolContextAndFailClosed() {
        when(budgetRepository.findByDepartmentIgnoreCaseOrderByExpenseTypeAsc("TI"))
                .thenReturn(
                        List.of(
                                new Budget("TI", ExpenseType.CAPEX, new BigDecimal("50000.00")),
                                new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"))));

        TurnContextCollector collector = new TurnContextCollector();
        ToolContext ctx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_DEPARTMENT,
                                "TI",
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                collector,
                                ProcurementTools.CTX_PRIVILEGED_READ,
                                true));

        var result = procurementTools.getDepartmentBudgets(ctx);
        assertThat(result).hasSize(2);
        assertThat(collector.budgetSummaries()).hasSize(2);

        assertThatThrownBy(() -> procurementTools.getDepartmentBudgets(new ToolContext(Map.of())))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(
                        () ->
                                procurementTools.getDepartmentBudgets(
                                        new ToolContext(
                                                Map.of(
                                                        ProcurementTools.CTX_PRIVILEGED_READ,
                                                        true))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("department");
    }

    @Test
    void shouldIsolateListMyOrdersByRequesterFromToolContextAndFailClosed() {
        PurchaseOrder aliceOrder =
                new PurchaseOrder(
                        "k-a1",
                        "alice",
                        "TI",
                        1L,
                        "monitor 27 polegadas",
                        1,
                        null,
                        1L,
                        new BigDecimal("1800.00"),
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        OrderStatus.PENDING_APPROVAL,
                        "MANAGER_APPROVAL_UP_TO_5000",
                        null,
                        OffsetDateTime.parse("2026-12-27T12:00:00Z"));
        setId(aliceOrder, 10L);

        when(orderRepository.findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
                        "alice", PageRequest.of(0, 10)))
                .thenReturn(List.of(aliceOrder));
        when(orderRepository.findByIdAndRequesterNormalized(99L, "alice"))
                .thenReturn(Optional.empty());

        TurnContextCollector aliceCollector = new TurnContextCollector();
        ToolContext aliceCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_REQUESTER,
                                "alice",
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                aliceCollector));

        var list = procurementTools.listMyOrders(null, 50, aliceCtx);
        assertThat(list.found()).isTrue();
        assertThat(list.orders()).hasSize(1);
        assertThat(list.orders().getFirst().id()).isEqualTo(10L);
        assertThat(aliceCollector.orderSummaries()).hasSize(1);

        var otherOrder = procurementTools.listMyOrders(99L, null, aliceCtx);
        assertThat(otherOrder.found()).isFalse();
        assertThat(otherOrder.orders()).isEmpty();

        assertThatThrownBy(() -> procurementTools.listMyOrders(null, 5, new ToolContext(Map.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("requester");
        verifyNoInteractions(orderService);
    }

    @Test
    void shouldIsolateTurnContextCollectorPerRequestAndEnforceCaps() {
        TurnContextCollector aliceCollector = new TurnContextCollector();
        TurnContextCollector bobCollector = new TurnContextCollector();

        for (int i = 1; i <= 12; i++) {
            aliceCollector.addCatalogOption(
                    new CatalogLookupResponse(
                            (long) i,
                            "item-" + i,
                            ItemCategory.HARDWARE,
                            "cap-" + i,
                            BillingCycle.ONE_TIME,
                            DataClassification.INTERNAL,
                            true,
                            BigDecimal.TEN,
                            ExpenseType.OPEX,
                            0,
                            3L));
            aliceCollector.addOrderSummary(
                    new ProcurementTools.OrderSummary(
                            (long) i,
                            "item-" + i,
                            1,
                            BigDecimal.TEN,
                            OrderStatus.APPROVED,
                            "AUTO",
                            "OPEX",
                            OffsetDateTime.parse("2026-12-27T12:00:00Z")));
            aliceCollector.addBudgetSummary(
                    new ProcurementTools.BudgetSummary(
                            "TI",
                            "TYPE-" + i,
                            BigDecimal.TEN,
                            BigDecimal.ZERO,
                            BigDecimal.ZERO,
                            BigDecimal.TEN));
        }

        bobCollector.addCatalogOption(
                new CatalogLookupResponse(
                        999L,
                        "bob-item",
                        ItemCategory.SAAS,
                        "bob-cap",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true,
                        BigDecimal.ONE,
                        ExpenseType.OPEX,
                        0,
                        3L));

        assertThat(aliceCollector.catalogOptions()).hasSize(5);
        assertThat(aliceCollector.orderSummaries()).hasSize(10);
        assertThat(aliceCollector.budgetSummaries()).hasSize(4);
        assertThat(bobCollector.catalogOptions())
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("bob-item");
        assertThat(bobCollector.orderSummaries()).isEmpty();
        assertThat(bobCollector.budgetSummaries()).isEmpty();
    }

    @Test
    void shouldNotExposeDepartmentAsToolParamInBudgetOrSubmitTools() {
        for (Method method : ProcurementTools.class.getDeclaredMethods()) {
            if (method.getName().equals("getDepartmentBudgets")
                    || method.getName().equals("submitPurchaseOrder")) {
                assertThat(method.getParameters())
                        .noneMatch(
                                param ->
                                        param.isAnnotationPresent(ToolParam.class)
                                                && param.getAnnotation(ToolParam.class)
                                                        .description()
                                                        .toLowerCase()
                                                        .contains("departamento"));
                assertThat(method.getParameters())
                        .noneMatch(param -> param.getName().equalsIgnoreCase("department"));
            }
        }
    }

    @Test
    void shouldDelegateOrderSubmissionForAgentUsingToolContextAndBlockSecondCall() {
        PurchaseOrder saved =
                new PurchaseOrder(
                        "key-1",
                        "gui",
                        "TI",
                        "windows-server",
                        2,
                        null,
                        BigDecimal.ZERO,
                        OrderStatus.REJECTED,
                        "Item nao homologado no catalogo de TI: windows-server");
        when(orderService.createOrderForAgent(eq("key-1"), any(), eq("hash-1")))
                .thenReturn(new OrderService.CreateOrderResult(saved, true));

        ToolContext ctx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY, "key-1",
                                ProcurementTools.CTX_REQUESTER, "gui",
                                ProcurementTools.CTX_DEPARTMENT, "TI",
                                ProcurementTools.CTX_REQUEST_HASH, "hash-1",
                                ProcurementTools.CTX_SUBMITTED_GUARD, new AtomicBoolean(false)));

        var response =
                procurementTools.submitPurchaseOrder(
                        "windows-server", 2, null, null, "licenca", ctx);

        assertThat(response.status()).isEqualTo(OrderStatus.REJECTED);
        verify(orderService).createOrderForAgent(eq("key-1"), any(), eq("hash-1"));

        assertThatThrownBy(
                        () ->
                                procurementTools.submitPurchaseOrder(
                                        "windows-server", 2, null, null, "segunda tentativa", ctx))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ja foi chamada");
    }

    @Test
    void shouldFailClosedWhenDepartmentMissingInSubmitPurchaseOrderToolContext() {
        ToolContext ctx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY, "key-2",
                                ProcurementTools.CTX_REQUESTER, "gui",
                                ProcurementTools.CTX_REQUEST_HASH, "hash-2",
                                ProcurementTools.CTX_SUBMITTED_GUARD, new AtomicBoolean(false)));

        assertThatThrownBy(
                        () ->
                                procurementTools.submitPurchaseOrder(
                                        "mouse sem fio", 1, 1L, null, "ok", ctx))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("department");
        verifyNoInteractions(orderService);
    }

    @Test
    void shouldRejectInvalidItemOrQuantityAndNonStringContextValuesInSubmitPurchaseOrder() {
        ToolContext validCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY,
                                "key-val",
                                ProcurementTools.CTX_REQUESTER,
                                "gui",
                                ProcurementTools.CTX_DEPARTMENT,
                                "TI",
                                ProcurementTools.CTX_REQUEST_HASH,
                                "hash-val",
                                ProcurementTools.CTX_SUBMITTED_GUARD,
                                new AtomicBoolean(false)));

        assertThatThrownBy(
                        () ->
                                procurementTools.submitPurchaseOrder(
                                        "   ", 1, null, null, "ok", validCtx))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("item");
        assertThatThrownBy(
                        () ->
                                procurementTools.submitPurchaseOrder(
                                        "mouse", 0, null, null, "ok", validCtx))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Quantidade");
        assertThatThrownBy(
                        () ->
                                procurementTools.submitPurchaseOrder(
                                        "mouse", 10_001, null, null, "ok", validCtx))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Quantidade");

        ToolContext wrongTypeCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY,
                                12345,
                                ProcurementTools.CTX_REQUESTER,
                                "gui",
                                ProcurementTools.CTX_DEPARTMENT,
                                "TI"));
        assertThatThrownBy(
                        () ->
                                procurementTools.submitPurchaseOrder(
                                        "mouse", 1, null, null, "ok", wrongTypeCtx))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("idempotencyKey");
        verifyNoInteractions(orderService);
    }

    @Test
    void shouldReturnSuggestionsWhenMultipleHighConfidenceCandidatesMatchInInventoryTool() {
        CatalogLookupResponse monitor24 =
                new CatalogLookupResponse(
                        1L,
                        "monitor 24 polegadas",
                        ItemCategory.HARDWARE,
                        "hardware_monitor",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true,
                        new BigDecimal("1200.00"),
                        ExpenseType.CAPEX,
                        0,
                        3L);
        CatalogLookupResponse monitor27 =
                new CatalogLookupResponse(
                        2L,
                        "monitor 27 polegadas",
                        ItemCategory.HARDWARE,
                        "hardware_monitor",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true,
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        0,
                        3L);

        when(catalogItemRepository.findByNormalizedItemName("monitor"))
                .thenReturn(Optional.empty());
        when(catalogLookupService.searchCatalogScored("monitor", 5))
                .thenReturn(
                        List.of(
                                new CatalogLookupService.ScoredCatalogMatch(monitor24, 70),
                                new CatalogLookupService.ScoredCatalogMatch(monitor27, 70)));

        var result =
                procurementTools.checkInternalInventoryAndCatalog(
                        "monitor",
                        new ToolContext(Map.of(ProcurementTools.CTX_PRIVILEGED_READ, true)));
        assertThat(result.found()).isFalse();
        assertThat(result.suggestedItems()).containsExactly(monitor24, monitor27);
    }

    @Test
    void shouldNotAutoSelectPurelyVectorMatchInInventoryOrQuoteTools() {
        CatalogLookupResponse monitor27 =
                new CatalogLookupResponse(
                        11L,
                        "monitor 27 polegadas",
                        ItemCategory.HARDWARE,
                        "hardware_monitor",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true,
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        0,
                        3L);

        when(catalogItemRepository.findByNormalizedItemName("tela grande para edicao"))
                .thenReturn(Optional.empty());
        when(quoteRepository.findActiveQuotesByItemName(
                        "tela grande para edicao", SupplierStatus.ACTIVE))
                .thenReturn(List.of());
        when(catalogLookupService.searchCatalogScored("tela grande para edicao", 5))
                .thenReturn(
                        List.of(
                                new CatalogLookupService.ScoredCatalogMatch(
                                        monitor27, CatalogLookupService.MAX_VECTOR_ONLY_SCORE)));

        var invResult =
                procurementTools.checkInternalInventoryAndCatalog(
                        "tela grande para edicao",
                        new ToolContext(Map.of(ProcurementTools.CTX_PRIVILEGED_READ, true)));
        assertThat(invResult.found()).isFalse();
        assertThat(invResult.suggestedItems()).containsExactly(monitor27);

        var quotes =
                procurementTools.listQuotesForItem(
                        "tela grande para edicao",
                        new ToolContext(Map.of(ProcurementTools.CTX_PRIVILEGED_READ, true)));
        assertThat(quotes).isEmpty();
    }

    @Test
    void shouldFailClosedInSubmitPurchaseOrderWhenResponseModeIsQuery() {
        ToolContext queryCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_RESPONSE_MODE,
                                AgentResponseMode.QUERY,
                                ProcurementTools.CTX_IDEMPOTENCY_KEY,
                                "key-q",
                                ProcurementTools.CTX_REQUESTER,
                                "gui",
                                ProcurementTools.CTX_DEPARTMENT,
                                "TI",
                                ProcurementTools.CTX_REQUEST_HASH,
                                "hash-q",
                                ProcurementTools.CTX_SUBMITTED_GUARD,
                                new AtomicBoolean(false)));

        assertThatThrownBy(
                        () ->
                                procurementTools.submitPurchaseOrder(
                                        "mouse sem fio", 1, null, null, "consulta", queryCtx))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("QUERY");
        verifyNoInteractions(orderService);
    }

    @Test
    void shouldRecordAllowlistedPolicyRejectionAndExcludeToolFromReadOnlyCallbacks() {
        TurnContextCollector collector = new TurnContextCollector();
        ToolContext txCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_RESPONSE_MODE,
                                AgentResponseMode.TRANSACTION,
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                collector));

        ProcurementTools.PolicyRejectionSignal signal =
                procurementTools.reportPolicyRejection(
                        "policy_split_order_attempt",
                        "Tentativa de fracionamento bloqueada.\r\n",
                        txCtx);

        assertThat(signal.ruleCode()).isEqualTo("POLICY_SPLIT_ORDER_ATTEMPT");
        assertThat(signal.reason()).isEqualTo("Tentativa de fracionamento bloqueada.");
        assertThat(collector.policyRejection()).isEqualTo(signal);

        List<String> readOnlyToolNames =
                java.util.Arrays.stream(procurementTools.readOnlyToolCallbacks())
                        .map(cb -> cb.getToolDefinition().name())
                        .toList();
        assertThat(readOnlyToolNames)
                .doesNotContain("submitPurchaseOrder", "reportPolicyRejection");
    }

    @Test
    void shouldCacheReadOnlyToolCallbacksAndReturnDefensiveClone() {
        ToolCallback[] first = procurementTools.readOnlyToolCallbacks();
        ToolCallback[] second = procurementTools.readOnlyToolCallbacks();

        assertThat(first).isNotEmpty();
        assertThat(second).hasSameSizeAs(first);
        assertThat(second).isNotSameAs(first);

        for (int i = 0; i < first.length; i++) {
            assertThat(second[i]).isSameAs(first[i]);
        }

        List<String> names =
                java.util.Arrays.stream(first).map(cb -> cb.getToolDefinition().name()).toList();
        assertThat(names)
                .doesNotContain(
                        ProcurementTools.SUBMIT_TOOL_NAME,
                        ProcurementTools.REPORT_POLICY_REJECTION_TOOL_NAME);

        ToolCallback originalFirstElement = first[0];
        first[0] = null;

        ToolCallback[] third = procurementTools.readOnlyToolCallbacks();
        assertThat(third[0]).isSameAs(originalFirstElement);
    }

    @Test
    void shouldRejectDisallowedOrUnknownPolicyRejectionCodesAndQueryMode() {
        TurnContextCollector collector = new TurnContextCollector();
        ToolContext txCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_RESPONSE_MODE,
                                AgentResponseMode.TRANSACTION,
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                collector));
        ToolContext queryCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_RESPONSE_MODE,
                                AgentResponseMode.QUERY,
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                collector));

        for (String disallowed :
                List.of("APPROVED", "PENDING_APPROVAL", "AUTO_APPROVAL_UP_TO_500", "CUSTOM_FAKE")) {
            assertThatThrownBy(
                            () ->
                                    procurementTools.reportPolicyRejection(
                                            disallowed, "tentativa", txCtx))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(collector.policyRejection()).isNull();

        assertThatThrownBy(
                        () ->
                                procurementTools.reportPolicyRejection(
                                        "POLICY_SPLIT_ORDER_ATTEMPT", "motivo", queryCtx))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TRANSACTION");
        assertThat(collector.policyRejection()).isNull();

        ToolContext missingModeCtx =
                new ToolContext(Map.of(ProcurementTools.CTX_TURN_COLLECTOR, collector));
        assertThatThrownBy(
                        () ->
                                procurementTools.reportPolicyRejection(
                                        "POLICY_SPLIT_ORDER_ATTEMPT", "motivo", missingModeCtx))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TRANSACTION");
        assertThat(collector.policyRejection()).isNull();

        String dirtyFakeCode = "BAD\r\nCODE\u0000" + "X".repeat(120);
        assertThatThrownBy(
                        () ->
                                procurementTools.reportPolicyRejection(
                                        dirtyFakeCode, "motivo", txCtx))
                .isInstanceOf(IllegalArgumentException.class)
                .satisfies(
                        ex -> {
                            assertThat(ex.getMessage()).doesNotContain("\r", "\n", "\u0000");
                            assertThat(ex.getMessage().length()).isLessThan(130);
                        });
        assertThat(collector.policyRejection()).isNull();
    }

    @Test
    void shouldSanitizeControlCharsAndTruncatePolicyRejectionReasonInToolAndCollector() {
        TurnContextCollector collector = new TurnContextCollector();
        ToolContext txCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_RESPONSE_MODE,
                                AgentResponseMode.TRANSACTION,
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                collector));

        String rawReason = "Bloqueado\u0000\r\n\t" + "A".repeat(600);
        ProcurementTools.PolicyRejectionSignal signal =
                procurementTools.reportPolicyRejection("SUPPLIER_BLOCKED", rawReason, txCtx);

        assertThat(signal.reason())
                .doesNotContain("\u0000", "\r", "\n", "\t")
                .hasSize(ProcurementTools.MAX_REJECTION_REASON_LENGTH);
        assertThat(collector.policyRejection()).isEqualTo(signal);

        TurnContextCollector directCollector = new TurnContextCollector();
        directCollector.recordPolicyRejection("SUPPLIER_BLOCKED", rawReason);
        assertThat(directCollector.policyRejection().reason())
                .doesNotContain("\u0000", "\r", "\n", "\t")
                .hasSize(ProcurementTools.MAX_REJECTION_REASON_LENGTH);
    }

    @Test
    void shouldListRecentOrdersWhenOrderIdIsZeroOrNegative() {
        PurchaseOrder aliceOrder =
                new PurchaseOrder(
                        "k-a1",
                        "alice",
                        "TI",
                        1L,
                        "mouse sem fio",
                        2,
                        null,
                        1L,
                        new BigDecimal("150.00"),
                        new BigDecimal("300.00"),
                        ExpenseType.OPEX,
                        OrderStatus.APPROVED,
                        "AUTO_APPROVAL_UP_TO_500",
                        null,
                        OffsetDateTime.parse("2026-12-27T12:00:00Z"));
        setId(aliceOrder, 10L);

        when(orderRepository.findByRequesterNormalizedOrderByCreatedAtDescIdDesc(
                        "alice", PageRequest.of(0, 5)))
                .thenReturn(List.of(aliceOrder));

        TurnContextCollector collector = new TurnContextCollector();
        ToolContext aliceCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_REQUESTER,
                                "alice",
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                collector));

        var zeroResult = procurementTools.listMyOrders(0L, 5, aliceCtx);
        var negativeResult = procurementTools.listMyOrders(-1L, null, aliceCtx);

        assertThat(zeroResult.found()).isTrue();
        assertThat(zeroResult.orders())
                .extracting(ProcurementTools.OrderSummary::id)
                .containsExactly(10L);
        assertThat(negativeResult.found()).isTrue();
        assertThat(negativeResult.orders())
                .extracting(ProcurementTools.OrderSummary::id)
                .containsExactly(10L);
        verify(orderRepository, never()).findByIdAndRequesterNormalized(any(), any());
        verify(orderRepository, times(2))
                .findByRequesterNormalizedOrderByCreatedAtDescIdDesc("alice", PageRequest.of(0, 5));
    }

    @Test
    void shouldNormalizeNonPositiveSupplierIdAndMaxDeliveryDaysInSubmitPurchaseOrder() {
        PurchaseOrder saved =
                new PurchaseOrder(
                        "k-norm",
                        "gui",
                        "TI",
                        1L,
                        "mouse sem fio",
                        2,
                        null,
                        1L,
                        new BigDecimal("150.00"),
                        new BigDecimal("300.00"),
                        ExpenseType.OPEX,
                        OrderStatus.APPROVED,
                        "AUTO_APPROVAL_UP_TO_500",
                        null,
                        OffsetDateTime.parse("2026-12-27T12:00:00Z"));
        setId(saved, 42L);
        when(orderService.createOrderForAgent(any(), any(), any()))
                .thenReturn(new OrderService.CreateOrderResult(saved, true));

        ToolContext ctxZero =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY,
                                "key-zero",
                                ProcurementTools.CTX_REQUESTER,
                                "gui",
                                ProcurementTools.CTX_DEPARTMENT,
                                "TI",
                                ProcurementTools.CTX_REQUEST_HASH,
                                "hash-zero",
                                ProcurementTools.CTX_SUBMITTED_GUARD,
                                new AtomicBoolean(false)));
        ToolContext ctxNegative =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY,
                                "key-neg",
                                ProcurementTools.CTX_REQUESTER,
                                "gui",
                                ProcurementTools.CTX_DEPARTMENT,
                                "TI",
                                ProcurementTools.CTX_REQUEST_HASH,
                                "hash-neg",
                                ProcurementTools.CTX_SUBMITTED_GUARD,
                                new AtomicBoolean(false)));
        ToolContext ctxPositive =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY,
                                "key-pos",
                                ProcurementTools.CTX_REQUESTER,
                                "gui",
                                ProcurementTools.CTX_DEPARTMENT,
                                "TI",
                                ProcurementTools.CTX_REQUEST_HASH,
                                "hash-pos",
                                ProcurementTools.CTX_SUBMITTED_GUARD,
                                new AtomicBoolean(false)));

        procurementTools.submitPurchaseOrder("mouse sem fio", 2, 0L, 0, "sem pressa", ctxZero);
        procurementTools.submitPurchaseOrder(
                "mouse sem fio", 2, -5L, -3, "sem pressa", ctxNegative);
        procurementTools.submitPurchaseOrder("mouse sem fio", 2, 2L, 5, "prazo 5d", ctxPositive);

        ArgumentCaptor<CreateOrderRequest> captor =
                ArgumentCaptor.forClass(CreateOrderRequest.class);
        verify(orderService, times(3)).createOrderForAgent(any(), captor.capture(), any());
        List<CreateOrderRequest> captured = captor.getAllValues();

        assertThat(captured.get(0).supplierId()).isNull();
        assertThat(captured.get(0).maxDeliveryDays()).isNull();
        assertThat(captured.get(1).supplierId()).isNull();
        assertThat(captured.get(1).maxDeliveryDays()).isNull();
        assertThat(captured.get(2).supplierId()).isEqualTo(2L);
        assertThat(captured.get(2).maxDeliveryDays()).isEqualTo(5);
    }

    @Test
    void shouldMarkOptionalToolParamsNotRequiredInGeneratedInputSchema() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        Map<String, ToolCallback> callbacksByName = new HashMap<>();
        for (ToolCallback cb : ToolCallbacks.from(procurementTools)) {
            callbacksByName.put(cb.getToolDefinition().name(), cb);
        }

        assertThat(callbacksByName)
                .containsKeys("searchCatalog", "listMyOrders", "submitPurchaseOrder");

        List<String> searchRequired =
                readRequiredFields(mapper, callbacksByName.get("searchCatalog"));
        assertThat(searchRequired).contains("query").doesNotContain("limit");

        List<String> listOrdersRequired =
                readRequiredFields(mapper, callbacksByName.get("listMyOrders"));
        assertThat(listOrdersRequired).doesNotContain("orderId", "limit");

        List<String> submitRequired =
                readRequiredFields(mapper, callbacksByName.get("submitPurchaseOrder"));
        assertThat(submitRequired)
                .contains("itemName", "quantity", "justification")
                .doesNotContain("supplierId", "maxDeliveryDays");
    }

    @Test
    void shouldNotMarkUncatalogedItemNotFoundForGenericUmbrellaQueries() {
        CatalogLookupService realNormalizer =
                new CatalogLookupService(
                        catalogItemRepository,
                        mock(com.portfolio.procurement.repository.SupplierRepository.class),
                        quoteRepository,
                        inventoryRepository,
                        mock(PolicyService.class),
                        Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC));

        List<String> umbrellaTerms =
                List.of(
                        "equipamento",
                        "equipamentos",
                        "equipamentos de TI",
                        "equipamentos de TI?",
                        "equipamento de ti",
                        "equipamento ti",
                        "equipamento-de-ti",
                        "itens para o time",
                        "equipamentos para um time",
                        "periféricos pro squad",
                        "material de informatica",
                        "ferramentas da empresa",
                        "ferramentas da minha empresa",
                        "equipamentos de ti para o squad",
                        "material",
                        "materiais",
                        "item",
                        "itens",
                        "produto",
                        "produtos",
                        "periferico",
                        "perifericos",
                        "periférico",
                        "software",
                        "softwares",
                        "hardware",
                        "ferramenta",
                        "ferramentas",
                        "licenca",
                        "licencas",
                        "licença",
                        "coisa",
                        "coisas",
                        "algo",
                        "tudo",
                        "EQUIPAMENTOS",
                        "\u0301",
                        "",
                        "   ");

        for (String term : umbrellaTerms) {
            String realNormalized = realNormalizer.normalizeSearchTerm(term);
            when(catalogLookupService.normalizeSearchTerm(term)).thenReturn(realNormalized);
            when(catalogLookupService.searchCatalogScored(
                            term, CatalogLookupService.DEFAULT_SEARCH_LIMIT))
                    .thenReturn(List.of());
            TurnContextCollector collector = new TurnContextCollector();
            ToolContext ctx =
                    new ToolContext(Map.of(ProcurementTools.CTX_TURN_COLLECTOR, collector));

            var result = procurementTools.searchCatalog(term, null, ctx);

            assertThat(result.found()).as("umbrella term '%s' found", term).isFalse();
            assertThat(result.similarSoftwareItems())
                    .as("umbrella term '%s' must NOT return unrelated similar software", term)
                    .isEmpty();
            assertThat(collector.isUncatalogedItemNotFound())
                    .as(
                            "umbrella term '%s' (normalized='%s') must NOT mark uncatalogedItemNotFound",
                            term, realNormalized)
                    .isFalse();
        }
        assertThat(ProcurementTools.isGenericUmbrellaQuery(null)).isTrue();
        assertThat(realNormalizer.normalizeSearchTerm("itens")).isEqualTo("item");
        verify(catalogLookupService, never())
                .findSanctionedByCategory(eq(ItemCategory.SAAS), anyInt());

        CatalogLookupResponse sampleSaas =
                new CatalogLookupResponse(
                        99L,
                        "jira software",
                        ItemCategory.SAAS,
                        "project_mgmt",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true,
                        null,
                        ExpenseType.OPEX,
                        0,
                        0L);
        when(catalogLookupService.findSanctionedByCategory(ItemCategory.SAAS, 3))
                .thenReturn(List.of(sampleSaas));

        for (String specificMissing :
                List.of(
                        "windows-server",
                        "windows server",
                        "photoshop",
                        "slack",
                        "software de design",
                        "ferramenta de crm",
                        "notebook ti",
                        "equipamento de rede")) {
            String realNormalized = realNormalizer.normalizeSearchTerm(specificMissing);
            when(catalogLookupService.normalizeSearchTerm(specificMissing))
                    .thenReturn(realNormalized);
            when(catalogLookupService.searchCatalogScored(
                            specificMissing, CatalogLookupService.DEFAULT_SEARCH_LIMIT))
                    .thenReturn(List.of());
            TurnContextCollector collector = new TurnContextCollector();
            ToolContext ctx =
                    new ToolContext(
                            Map.of(
                                    ProcurementTools.CTX_TURN_COLLECTOR,
                                    collector,
                                    ProcurementTools.CTX_PRIVILEGED_READ,
                                    true));

            var result = procurementTools.searchCatalog(specificMissing, null, ctx);

            assertThat(result.found()).as("missing term '%s' found", specificMissing).isFalse();
            assertThat(result.similarSoftwareItems())
                    .as(
                            "missing term '%s' should suggest sanctioned SaaS alternatives",
                            specificMissing)
                    .containsExactly(sampleSaas);
            assertThat(collector.isUncatalogedItemNotFound())
                    .as(
                            "missing term '%s' (normalized='%s') MUST mark uncatalogedItemNotFound",
                            specificMissing, realNormalized)
                    .isTrue();
        }
        verify(catalogLookupService, times(8)).findSanctionedByCategory(ItemCategory.SAAS, 3);
    }

    @Test
    void shouldIsolateOperationalToolsetAndRedactManagementFields() {
        List<String> opQueryTools =
                java.util.Arrays.stream(
                                procurementTools.toolCallbacksFor(
                                        com.portfolio.procurement.model.AgentResponseMode.QUERY,
                                        false))
                        .map(cb -> cb.getToolDefinition().name())
                        .toList();
        assertThat(opQueryTools)
                .contains("searchCatalog", "checkInternalInventoryAndCatalog", "listMyOrders")
                .doesNotContain(
                        "getDepartmentBudgets",
                        "listQuotesForItem",
                        "submitPurchaseOrder",
                        "reportPolicyRejection");

        List<String> opTxTools =
                java.util.Arrays.stream(
                                procurementTools.toolCallbacksFor(
                                        com.portfolio.procurement.model.AgentResponseMode
                                                .TRANSACTION,
                                        false))
                        .map(cb -> cb.getToolDefinition().name())
                        .toList();
        assertThat(opTxTools)
                .contains(
                        "searchCatalog",
                        "checkInternalInventoryAndCatalog",
                        "listMyOrders",
                        "submitPurchaseOrder",
                        "reportPolicyRejection")
                .doesNotContain("getDepartmentBudgets", "listQuotesForItem");

        List<String> privQueryTools =
                java.util.Arrays.stream(
                                procurementTools.toolCallbacksFor(
                                        com.portfolio.procurement.model.AgentResponseMode.QUERY,
                                        true))
                        .map(cb -> cb.getToolDefinition().name())
                        .toList();
        assertThat(privQueryTools).contains("getDepartmentBudgets", "listQuotesForItem");

        assertThatThrownBy(
                        () ->
                                procurementTools.listQuotesForItem(
                                        "monitor", new ToolContext(Map.of())))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThatThrownBy(() -> procurementTools.getDepartmentBudgets(new ToolContext(Map.of())))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);

        CatalogLookupResponse raw =
                new CatalogLookupResponse(
                        1L,
                        "monitor 27 polegadas",
                        ItemCategory.HARDWARE,
                        "hardware_monitor",
                        BillingCycle.ONE_TIME,
                        DataClassification.INTERNAL,
                        true,
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        4,
                        3L);
        when(catalogLookupService.normalizeSearchTerm("monitor")).thenReturn("monitor");
        when(catalogLookupService.searchCatalogScored("monitor", 5))
                .thenReturn(List.of(new CatalogLookupService.ScoredCatalogMatch(raw, 100)));

        TurnContextCollector opCollector = new TurnContextCollector();
        ToolContext opCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_TURN_COLLECTOR,
                                opCollector,
                                ProcurementTools.CTX_PRIVILEGED_READ,
                                false));
        var opResult = procurementTools.searchCatalog("monitor", 5, opCtx);
        assertThat(opResult.matches()).hasSize(1);
        assertThat(opResult.matches().getFirst().referenceUnitPrice()).isNull();
        assertThat(opResult.matches().getFirst().expenseType()).isNull();
        assertThat(opResult.matches().getFirst().availableInternalQuantity()).isNull();
        assertThat(opResult.matches().getFirst().activeQuotesCount()).isNull();
        assertThat(opCollector.catalogOptions().getFirst().referenceUnitPrice()).isNull();

        String stockRedacted =
                com.portfolio.procurement.security.OperationalRedactionSupport
                        .redactRejectionReason(
                                "INTERNAL_STOCK_OR_LICENSE_AVAILABLE",
                                "Saldo interno disponivel (5 unid.) para alocacao via Service Desk/ITAM. Fontes: LOT-99");
        assertThat(stockRedacted).doesNotContain("Fontes:").doesNotContain("LOT-99");

        String quoteRedacted =
                com.portfolio.procurement.security.OperationalRedactionSupport
                        .redactRejectionReason(
                                "SUBOPTIMAL_QUOTE_SELECTED",
                                "Existe cotacao elegivel mais vantajosa (MegaTI, R$ 100.00, 1 dia)");
        assertThat(quoteRedacted).doesNotContain("MegaTI").doesNotContain("100.00");
    }

    @Test
    void shouldRedactSubmitPurchaseOrderResponseForOperationalCaller() {
        PurchaseOrder stockRejectedPo =
                new PurchaseOrder(
                        "k-stock-op",
                        "alice",
                        "TI",
                        null,
                        "monitor 27 polegadas",
                        1,
                        null,
                        null,
                        new BigDecimal("1800.00"),
                        new BigDecimal("1800.00"),
                        ExpenseType.CAPEX,
                        OrderStatus.REJECTED,
                        "INTERNAL_STOCK_OR_LICENSE_AVAILABLE",
                        "Saldo interno disponivel (5 unid.) para alocacao via Service Desk/ITAM. Fontes: LOT-99",
                        null);
        setId(stockRejectedPo, 77L);

        when(orderService.createOrderForAgent(eq("k-stock-op"), any(), eq("h-stock-op")))
                .thenReturn(new OrderService.CreateOrderResult(stockRejectedPo, true));

        ToolContext opCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY,
                                "k-stock-op",
                                ProcurementTools.CTX_REQUESTER,
                                "alice",
                                ProcurementTools.CTX_DEPARTMENT,
                                "TI",
                                ProcurementTools.CTX_REQUEST_HASH,
                                "h-stock-op",
                                ProcurementTools.CTX_PRIVILEGED_READ,
                                false));
        com.portfolio.procurement.dto.OrderResponse opResp =
                procurementTools.submitPurchaseOrder(
                        "monitor 27 polegadas", 1, null, null, "Monitor novo", opCtx);
        assertThat(opResp.rejectionReason())
                .isNotBlank()
                .doesNotContain("Fontes:")
                .doesNotContain("LOT-99");

        // Privileged caller retains source references
        ToolContext privCtx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY,
                                "k-stock-op",
                                ProcurementTools.CTX_REQUESTER,
                                "alice",
                                ProcurementTools.CTX_DEPARTMENT,
                                "TI",
                                ProcurementTools.CTX_REQUEST_HASH,
                                "h-stock-op",
                                ProcurementTools.CTX_PRIVILEGED_READ,
                                true));
        com.portfolio.procurement.dto.OrderResponse privResp =
                procurementTools.submitPurchaseOrder(
                        "monitor 27 polegadas", 1, null, null, "Monitor novo", privCtx);
        assertThat(privResp.rejectionReason()).contains("Fontes: LOT-99");
    }

    private static List<String> readRequiredFields(ObjectMapper mapper, ToolCallback callback)
            throws Exception {
        JsonNode schema = mapper.readTree(callback.getToolDefinition().inputSchema());
        JsonNode required = schema.get("required");
        if (required == null || !required.isArray()) {
            return List.of();
        }
        List<String> fields = new ArrayList<>();
        required.forEach(node -> fields.add(node.asText()));
        return fields;
    }
}
