package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.agent.tools.ProcurementTools;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.Budget;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.InternalInventory;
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
import com.portfolio.procurement.repository.QuoteRepository;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.model.ToolContext;

@ExtendWith(MockitoExtension.class)
class ProcurementToolsTest {

    @Mock private QuoteRepository quoteRepository;
    @Mock private BudgetRepository budgetRepository;
    @Mock private CatalogItemRepository catalogItemRepository;
    @Mock private InternalInventoryRepository inventoryRepository;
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

        var result = procurementTools.listQuotesForItem("crm corporativo");

        assertThat(result).hasSize(2);
        assertThat(result.getFirst().supplierName()).isEqualTo("SecureCorp");
        assertThat(result.getFirst().infosecValid()).isTrue();
        assertThat(result.getFirst().computedUnitAnnualTcv()).isEqualByComparingTo("1800.00");
        assertThat(result.get(1).supplierName()).isEqualTo("CheapUncert");
        assertThat(result.get(1).infosecValid()).isFalse();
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
        when(inventoryRepository.findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
                        "project_management", InventoryType.SAAS_LICENSE_POOL, 0))
                .thenReturn(
                        List.of(
                                new InternalInventory(
                                        2L,
                                        "project_management",
                                        InventoryType.SAAS_LICENSE_POOL,
                                        5,
                                        "POOL-1")));

        var summary = procurementTools.checkInternalInventoryAndCatalog("trello gratuito");

        assertThat(summary.found()).isTrue();
        assertThat(summary.sanctioned()).isFalse();
        assertThat(summary.sanctionedAlternatives()).containsExactly("jira software");
        assertThat(summary.totalAvailableInternalQuantity()).isEqualTo(5);
        assertThat(summary.sourceReferences()).containsExactly("POOL-1");
    }

    @Test
    void shouldReturnCapexAndOpexBudgets() {
        when(budgetRepository.findByDepartmentIgnoreCaseOrderByExpenseTypeAsc("TI"))
                .thenReturn(
                        List.of(
                                new Budget("TI", ExpenseType.CAPEX, new BigDecimal("50000.00")),
                                new Budget("TI", ExpenseType.OPEX, new BigDecimal("20000.00"))));
        when(budgetRepository.findByDepartmentIgnoreCaseOrderByExpenseTypeAsc("RH"))
                .thenReturn(List.of());

        assertThat(procurementTools.getDepartmentBudgets("TI")).hasSize(2);
        assertThat(procurementTools.getDepartmentBudgets("RH")).isEmpty();
    }

    @Test
    void shouldDelegateOrderSubmissionUsingToolContextAndBlockSecondCall() {
        PurchaseOrder saved =
                new PurchaseOrder(
                        "key-1",
                        "gui",
                        "TI",
                        "Mouse",
                        2,
                        1L,
                        new BigDecimal("240.00"),
                        OrderStatus.APPROVED,
                        null);
        when(orderService.createOrder(eq("key-1"), any(), eq("hash-1")))
                .thenReturn(new OrderService.CreateOrderResult(saved, true));

        ToolContext ctx =
                new ToolContext(
                        Map.of(
                                ProcurementTools.CTX_IDEMPOTENCY_KEY, "key-1",
                                ProcurementTools.CTX_REQUESTER, "gui",
                                ProcurementTools.CTX_REQUEST_HASH, "hash-1",
                                ProcurementTools.CTX_SUBMITTED_GUARD, new AtomicBoolean(false)));

        var response =
                procurementTools.submitPurchaseOrder(
                        "TI", "Mouse", 2, 1L, null, "menor preco", ctx);

        assertThat(response.status()).isEqualTo(OrderStatus.APPROVED);
        verify(orderService).createOrder(eq("key-1"), any(), eq("hash-1"));

        assertThatThrownBy(
                        () ->
                                procurementTools.submitPurchaseOrder(
                                        "TI", "Mouse", 2, 1L, null, "segunda tentativa", ctx))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("ja foi chamada");
    }
}
