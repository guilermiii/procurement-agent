package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.SupplierLookupResponse;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.InventoryType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.repository.SupplierRepository;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class CatalogLookupServiceTest {

    @Mock private CatalogItemRepository catalogItemRepository;
    @Mock private SupplierRepository supplierRepository;
    @Mock private QuoteRepository quoteRepository;
    @Mock private InternalInventoryRepository inventoryRepository;

    private CatalogLookupService service;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC);
        service =
                new CatalogLookupService(
                        catalogItemRepository,
                        supplierRepository,
                        quoteRepository,
                        inventoryRepository,
                        new PolicyService(),
                        fixedClock);
    }

    @Test
    void listsCatalogItemsWithReferencePriceExpenseTypeStockAndSorting() throws Exception {
        CatalogItem notebook =
                withId(
                        new CatalogItem(
                                "Notebook Dell",
                                ItemCategory.HARDWARE,
                                "laptop",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        10L);
        CatalogItem mouse =
                withId(
                        new CatalogItem(
                                "Mouse Sem Fio",
                                ItemCategory.PERIPHERAL,
                                "mouse",
                                BillingCycle.ONE_TIME,
                                DataClassification.PUBLIC,
                                true),
                        2L);
        CatalogItem trello =
                withId(
                        new CatalogItem(
                                "Trello",
                                ItemCategory.SAAS,
                                "task-management",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                false),
                        3L);

        Supplier active1 = withId(new Supplier("Dell", SupplierStatus.ACTIVE), 1L);
        Supplier active2 = withId(new Supplier("Kalunga", SupplierStatus.ACTIVE), 2L);

        Quote qExpensive =
                new Quote(active2, notebook, "Notebook Dell", new BigDecimal("4500.00"), 5);
        Quote qCheap = new Quote(active1, notebook, "Notebook Dell", new BigDecimal("3900.00"), 7);

        InternalInventory inv1 =
                new InternalInventory(10L, "laptop", InventoryType.HARDWARE_STOCK, 3, "almox-a");
        InternalInventory inv2 =
                new InternalInventory(10L, "laptop", InventoryType.HARDWARE_STOCK, 2, "almox-b");
        InternalInventory mismatched =
                new InternalInventory(
                        10L, "laptop", InventoryType.SAAS_LICENSE_POOL, 99, "wrong-type");
        InternalInventory sharedSaasPool =
                new InternalInventory(
                        999L, "task-management", InventoryType.SAAS_LICENSE_POOL, 7, "pool-jira");

        when(catalogItemRepository.findAll()).thenReturn(List.of(trello, notebook, mouse));
        when(quoteRepository.findAllBySupplierStatus(SupplierStatus.ACTIVE))
                .thenReturn(List.of(qExpensive, qCheap));
        when(inventoryRepository
                        .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Set.of(10L, 2L), InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of(inv1, inv2));

        List<CatalogLookupResponse> result = service.listCatalog(null);

        assertThat(result).hasSize(3);
        assertThat(result)
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("Mouse Sem Fio", "Notebook Dell", "Trello");

        CatalogLookupResponse mouseDto = result.get(0);
        assertThat(mouseDto.referenceUnitPrice()).isNull();
        assertThat(mouseDto.expenseType()).isEqualTo(ExpenseType.OPEX);
        assertThat(mouseDto.availableInternalQuantity()).isZero();
        assertThat(mouseDto.activeQuotesCount()).isZero();

        CatalogLookupResponse notebookDto = result.get(1);
        assertThat(notebookDto.referenceUnitPrice()).isEqualByComparingTo("3900.00");
        assertThat(notebookDto.expenseType()).isEqualTo(ExpenseType.CAPEX);
        assertThat(notebookDto.availableInternalQuantity()).isEqualTo(5);
        assertThat(notebookDto.activeQuotesCount()).isEqualTo(2);

        CatalogLookupResponse trelloDto = result.get(2);
        assertThat(trelloDto.sanctioned()).isFalse();
        assertThat(trelloDto.expenseType()).isEqualTo(ExpenseType.OPEX);
        assertThat(trelloDto.availableInternalQuantity()).isZero();
    }

    @Test
    void filtersMinReferencePriceByInfosecComplianceAndMatchesSuppliersIgnoringAccents()
            throws Exception {
        CatalogItem crm =
                withId(
                        new CatalogItem(
                                "CRM Corporativo",
                                ItemCategory.SAAS,
                                "crm",
                                BillingCycle.MONTHLY,
                                DataClassification.RESTRICTED_PII,
                                true),
                        50L);
        Supplier uncertCheap =
                withId(new Supplier("Cheap Uncert", SupplierStatus.ACTIVE, false, null, false), 1L);
        Supplier certNoDpa =
                withId(
                        new Supplier(
                                "Cert No Dpa",
                                SupplierStatus.ACTIVE,
                                true,
                                LocalDate.of(2027, 1, 1),
                                false),
                        2L);
        Supplier compliant =
                withId(
                        new Supplier(
                                "São Paulo Cloud",
                                SupplierStatus.ACTIVE,
                                true,
                                LocalDate.of(2026, 12, 28),
                                true),
                        3L);

        Quote qUncert = new Quote(uncertCheap, crm, "CRM Corporativo", new BigDecimal("80.00"), 1);
        Quote qNoDpa = new Quote(certNoDpa, crm, "CRM Corporativo", new BigDecimal("100.00"), 1);
        Quote qCompliant =
                new Quote(compliant, crm, "CRM Corporativo", new BigDecimal("120.00"), 2);

        when(catalogItemRepository.findAll()).thenReturn(List.of(crm));
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(50L, SupplierStatus.ACTIVE))
                .thenReturn(List.of(qUncert, qNoDpa, qCompliant));
        when(inventoryRepository
                        .findByCapabilityKeyInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Set.of("crm"), InventoryType.SAAS_LICENSE_POOL, 0))
                .thenReturn(List.of());

        List<CatalogLookupResponse> catalog = service.listCatalog(null);
        assertThat(catalog).hasSize(1);
        assertThat(catalog.getFirst().activeQuotesCount()).isEqualTo(3L);
        assertThat(catalog.getFirst().referenceUnitPrice()).isEqualByComparingTo("120.00");

        when(supplierRepository.findAll()).thenReturn(List.of(compliant, uncertCheap));
        when(quoteRepository.countQuotesGroupedBySupplier()).thenReturn(List.of());
        List<SupplierLookupResponse> suppliers = service.listSuppliers("sao paulo", null);
        assertThat(suppliers)
                .extracting(SupplierLookupResponse::name)
                .containsExactly("São Paulo Cloud");
    }

    @Test
    void ignoresInternalInventoryForCloudAndServiceCategories() throws Exception {
        CatalogItem cloud =
                withId(
                        new CatalogItem(
                                "AWS EC2",
                                ItemCategory.CLOUD,
                                "compute",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        20L);
        InternalInventory wrongCloudStock =
                new InternalInventory(20L, "compute", InventoryType.HARDWARE_STOCK, 4, "ignored");
        InternalInventory wrongCloudPool =
                new InternalInventory(
                        20L, "compute", InventoryType.SAAS_LICENSE_POOL, 6, "ignored");

        when(catalogItemRepository.findAll()).thenReturn(List.of(cloud));
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(20L, SupplierStatus.ACTIVE))
                .thenReturn(List.of());

        List<CatalogLookupResponse> result = service.listCatalog(null);
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().availableInternalQuantity()).isZero();
        verify(inventoryRepository, never()).findAll();
    }

    @Test
    void filtersCatalogBySearchQueryAcrossItemNameAndCapabilityKey() throws Exception {
        CatalogItem notebook =
                withId(
                        new CatalogItem(
                                "Notebook Dell",
                                ItemCategory.HARDWARE,
                                "corporate-laptop",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        1L);
        CatalogItem jira =
                withId(
                        new CatalogItem(
                                "Jira Software",
                                ItemCategory.SAAS,
                                "project-tracking",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        2L);

        when(catalogItemRepository.findAll()).thenReturn(List.of(notebook, jira));
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(1L, SupplierStatus.ACTIVE))
                .thenReturn(List.of());
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(2L, SupplierStatus.ACTIVE))
                .thenReturn(List.of());
        when(inventoryRepository
                        .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Set.of(1L), InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of());
        when(inventoryRepository
                        .findByCapabilityKeyInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Set.of("project-tracking"), InventoryType.SAAS_LICENSE_POOL, 0))
                .thenReturn(List.of());

        List<CatalogLookupResponse> byName = service.listCatalog("  DELL ");
        assertThat(byName)
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("Notebook Dell");

        List<CatalogLookupResponse> byCap = service.listCatalog("tracking");
        assertThat(byCap)
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("Jira Software");
    }

    @Test
    void searchCatalogFlexibleHandlesPluralAccentsHyphensPrefixesAndAliases() throws Exception {
        CatalogItem monitor =
                withId(
                        new CatalogItem(
                                "monitor 27 polegadas",
                                ItemCategory.HARDWARE,
                                "hardware_monitor",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        1L);
        CatalogItem dock =
                withId(
                        new CatalogItem(
                                "estacao dock usb",
                                ItemCategory.HARDWARE,
                                "hardware_dock",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        2L);
        CatalogItem notebook =
                withId(
                        new CatalogItem(
                                "notebook",
                                ItemCategory.HARDWARE,
                                "hardware_laptop",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        3L);
        CatalogItem mouse =
                withId(
                        new CatalogItem(
                                "mouse sem fio",
                                ItemCategory.PERIPHERAL,
                                "peripheral_mouse",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        4L);
        CatalogItem jira =
                withId(
                        new CatalogItem(
                                "jira software",
                                ItemCategory.SAAS,
                                "project-tracking",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        5L);
        CatalogItem licenca =
                withId(
                        new CatalogItem(
                                "licenca de software",
                                ItemCategory.SAAS,
                                "saas_general",
                                BillingCycle.MONTHLY,
                                DataClassification.INTERNAL,
                                true),
                        6L);

        when(catalogItemRepository.findAll())
                .thenReturn(List.of(monitor, dock, notebook, mouse, jira, licenca));
        when(quoteRepository.findAllBySupplierStatus(SupplierStatus.ACTIVE)).thenReturn(List.of());
        when(inventoryRepository
                        .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Mockito.anyCollection(),
                                Mockito.eq(InventoryType.HARDWARE_STOCK),
                                Mockito.eq(0)))
                .thenReturn(List.of());
        when(inventoryRepository
                        .findByCapabilityKeyInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Mockito.anyCollection(),
                                Mockito.eq(InventoryType.SAAS_LICENSE_POOL),
                                Mockito.eq(0)))
                .thenReturn(List.of());

        assertThat(service.searchCatalogFlexible("monitores", 5))
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("monitor 27 polegadas");

        assertThat(service.searchCatalogFlexible("estação dock", 5))
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("estacao dock usb");

        assertThat(service.searchCatalogFlexible("estações-dock", 5))
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("estacao dock usb");

        assertThat(service.searchCatalogFlexible("compra de mouses sem fio", 5))
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("mouse sem fio");

        assertThat(service.searchCatalogFlexible("tela", 5))
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("monitor 27 polegadas");

        assertThat(service.searchCatalogFlexible("laptop", 5))
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("notebook");

        var exactLicense = service.searchCatalogScored("licenca de software", 5);
        assertThat(exactLicense.getFirst().item().itemName()).isEqualTo("licenca de software");
        assertThat(exactLicense.getFirst().score())
                .isEqualTo(CatalogLookupService.SCORE_EXACT_ITEM_NAME);

        assertThat(service.searchCatalogFlexible("licencas de windows-server", 5)).isEmpty();
        assertThat(service.searchCatalogFlexible("windows-server", 5)).isEmpty();

        var trackingScored = service.searchCatalogScored("tracking", 5);
        assertThat(trackingScored).hasSize(1);
        assertThat(trackingScored.getFirst().item().itemName()).isEqualTo("jira software");
        assertThat(trackingScored.getFirst().score()).isEqualTo(60);

        assertThat(service.normalizeSearchTerm("licencas de windows-server"))
                .isEqualTo("windows server");
        assertThat(service.normalizeSearchTerm("  Estação-Dock  ")).isEqualTo("estacao dock");
    }

    @Test
    void searchCatalogFlexibleAppliesLimitsAndDefaultsForBlankQueries() throws Exception {
        List<CatalogItem> items = new java.util.ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            boolean sanctioned = i <= 10;
            items.add(
                    withId(
                            new CatalogItem(
                                    String.format("item %02d", i),
                                    ItemCategory.HARDWARE,
                                    "cap_" + i,
                                    BillingCycle.ONE_TIME,
                                    DataClassification.INTERNAL,
                                    sanctioned),
                            (long) i));
        }

        when(catalogItemRepository.findAll()).thenReturn(items);
        when(quoteRepository.findAllBySupplierStatus(SupplierStatus.ACTIVE)).thenReturn(List.of());
        when(inventoryRepository
                        .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Mockito.anyCollection(),
                                Mockito.eq(InventoryType.HARDWARE_STOCK),
                                Mockito.eq(0)))
                .thenReturn(List.of());

        assertThat(service.listCatalog(null)).hasSize(12);
        assertThat(service.searchCatalogFlexible(null, 0)).hasSize(5);
        assertThat(service.searchCatalogFlexible("   ", -3)).hasSize(5);
        assertThat(service.searchCatalogFlexible("item", 50)).hasSize(10);
        assertThat(service.searchCatalogFlexible("item", 3)).hasSize(3);
    }

    @Test
    void findsTopSanctionedItemsByCategorySortedAlphabetically() throws Exception {
        CatalogItem unsanctioned =
                withId(
                        new CatalogItem(
                                "trello gratuito",
                                ItemCategory.SAAS,
                                "project_management",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                false),
                        1L);
        CatalogItem zSaas =
                withId(
                        new CatalogItem(
                                "zoom pro",
                                ItemCategory.SAAS,
                                "video",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        2L);
        CatalogItem jira =
                withId(
                        new CatalogItem(
                                "jira software",
                                ItemCategory.SAAS,
                                "project_management",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        3L);
        CatalogItem crm =
                withId(
                        new CatalogItem(
                                "crm corporativo",
                                ItemCategory.SAAS,
                                "crm",
                                BillingCycle.MONTHLY,
                                DataClassification.RESTRICTED_PII,
                                true),
                        4L);
        CatalogItem slack =
                withId(
                        new CatalogItem(
                                "slack enterprise",
                                ItemCategory.SAAS,
                                "chat",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        5L);
        CatalogItem hardware =
                withId(
                        new CatalogItem(
                                "monitor 27 polegadas",
                                ItemCategory.HARDWARE,
                                "hardware_monitor",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        6L);

        when(catalogItemRepository.findAll())
                .thenReturn(List.of(unsanctioned, zSaas, jira, crm, slack, hardware));
        when(quoteRepository.findAllBySupplierStatus(SupplierStatus.ACTIVE)).thenReturn(List.of());
        when(inventoryRepository
                        .findByCapabilityKeyInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Set.of("crm", "project_management", "chat"),
                                InventoryType.SAAS_LICENSE_POOL,
                                0))
                .thenReturn(List.of());

        assertThat(service.findSanctionedByCategory(ItemCategory.SAAS, 3))
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("crm corporativo", "jira software", "slack enterprise");
    }

    @Test
    void listsSuppliersWithInfosecValidityQuoteCountAndStatusFilter() throws Exception {
        Supplier validActive =
                withId(
                        new Supplier(
                                "Zebra Tech",
                                SupplierStatus.ACTIVE,
                                true,
                                LocalDate.of(2026, 12, 28),
                                true),
                        1L);
        Supplier expiredActive =
                withId(
                        new Supplier(
                                "Alpha Cloud",
                                SupplierStatus.ACTIVE,
                                true,
                                LocalDate.of(2026, 12, 27),
                                false),
                        2L);
        Supplier blocked =
                withId(
                        new Supplier("Beta Blocked", SupplierStatus.BLOCKED, false, null, false),
                        3L);

        when(supplierRepository.findAll()).thenReturn(List.of(validActive, blocked, expiredActive));
        when(supplierRepository.findByStatus(SupplierStatus.ACTIVE))
                .thenReturn(List.of(validActive, expiredActive));
        when(quoteRepository.countQuotesGroupedBySupplier())
                .thenReturn(List.of(new Object[] {1L, 4L}, new Object[] {2L, 1L}));

        List<SupplierLookupResponse> all = service.listSuppliers(null, null);
        assertThat(all)
                .extracting(SupplierLookupResponse::name)
                .containsExactly("Alpha Cloud", "Beta Blocked", "Zebra Tech");
        assertThat(all.get(0).infosecValid()).isFalse();
        assertThat(all.get(0).quotesCount()).isEqualTo(1L);
        assertThat(all.get(1).infosecValid()).isFalse();
        assertThat(all.get(1).quotesCount()).isZero();
        assertThat(all.get(2).infosecValid()).isTrue();
        assertThat(all.get(2).quotesCount()).isEqualTo(4L);

        List<SupplierLookupResponse> onlyActive =
                service.listSuppliers(null, SupplierStatus.ACTIVE);
        assertThat(onlyActive)
                .extracting(SupplierLookupResponse::name)
                .containsExactly("Alpha Cloud", "Zebra Tech");
        verify(supplierRepository).findByStatus(SupplierStatus.ACTIVE);

        List<SupplierLookupResponse> searched = service.listSuppliers("zebra", null);
        assertThat(searched).extracting(SupplierLookupResponse::name).containsExactly("Zebra Tech");
    }

    @Test
    void hybridSearchUsesVectorFallbackBelowStrongMatchThresholdWhenLexicalMisses()
            throws Exception {
        CatalogItem monitor =
                withId(
                        new CatalogItem(
                                "monitor 27 polegadas",
                                ItemCategory.HARDWARE,
                                "hardware_monitor",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        1L);
        CatalogItem notebook =
                withId(
                        new CatalogItem(
                                "notebook",
                                ItemCategory.HARDWARE,
                                "hardware_laptop",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        2L);

        CatalogVectorSearchService vectorService = Mockito.mock(CatalogVectorSearchService.class);
        when(vectorService.isEnabled()).thenReturn(true);
        when(vectorService.searchSimilar("tela grande para edicao", 10))
                .thenReturn(List.of(new CatalogVectorSearchService.VectorCatalogMatch(1L, 0.92)));

        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC);
        CatalogLookupService hybridService =
                new CatalogLookupService(
                        catalogItemRepository,
                        supplierRepository,
                        quoteRepository,
                        inventoryRepository,
                        new PolicyService(),
                        fixedClock,
                        vectorService);

        when(catalogItemRepository.findAll()).thenReturn(List.of(monitor, notebook));
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(1L, SupplierStatus.ACTIVE))
                .thenReturn(List.of());
        when(inventoryRepository
                        .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Set.of(1L), InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of());

        List<CatalogLookupService.ScoredCatalogMatch> results =
                hybridService.searchCatalogScored("tela grande para edicao", 5);

        assertThat(results).hasSize(1);
        assertThat(results.getFirst().item().itemName()).isEqualTo("monitor 27 polegadas");
        assertThat(results.getFirst().score())
                .isBetween(1, CatalogLookupService.SCORE_PARTIAL_ITEM_NAME - 1);
    }

    @Test
    void hybridSearchReranksLexicalTiesWithoutOverridingExactMatches() throws Exception {
        CatalogItem alpha =
                withId(
                        new CatalogItem(
                                "adaptador alpha",
                                ItemCategory.PERIPHERAL,
                                "peripheral_adapter_a",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        1L);
        CatalogItem beta =
                withId(
                        new CatalogItem(
                                "adaptador beta",
                                ItemCategory.PERIPHERAL,
                                "peripheral_adapter_b",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        2L);
        CatalogItem exact =
                withId(
                        new CatalogItem(
                                "adaptador",
                                ItemCategory.PERIPHERAL,
                                "peripheral_generic",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        3L);

        CatalogVectorSearchService vectorService = Mockito.mock(CatalogVectorSearchService.class);
        when(vectorService.isEnabled()).thenReturn(true);
        when(vectorService.searchSimilar("adaptador", 10))
                .thenReturn(
                        List.of(
                                new CatalogVectorSearchService.VectorCatalogMatch(2L, 0.95),
                                new CatalogVectorSearchService.VectorCatalogMatch(1L, 0.40),
                                new CatalogVectorSearchService.VectorCatalogMatch(3L, 0.35)));

        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC);
        CatalogLookupService hybridService =
                new CatalogLookupService(
                        catalogItemRepository,
                        supplierRepository,
                        quoteRepository,
                        inventoryRepository,
                        new PolicyService(),
                        fixedClock,
                        vectorService);

        when(catalogItemRepository.findAll()).thenReturn(List.of(alpha, beta, exact));
        when(quoteRepository.findAllBySupplierStatus(SupplierStatus.ACTIVE)).thenReturn(List.of());
        when(inventoryRepository
                        .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Set.of(1L, 2L, 3L), InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of());

        List<CatalogLookupService.ScoredCatalogMatch> results =
                hybridService.searchCatalogScored("adaptador", 5);

        assertThat(results)
                .extracting(m -> m.item().itemName())
                .containsExactly("adaptador", "adaptador beta", "adaptador alpha");
        assertThat(results.get(0).score()).isEqualTo(CatalogLookupService.SCORE_EXACT_ITEM_NAME);
        assertThat(results.get(1).score()).isGreaterThan(results.get(2).score());
        assertThat(results.get(1).score())
                .isLessThan(CatalogLookupService.SCORE_EXACT_CAPABILITY_KEY);
    }

    @Test
    void combineHybridScoreRespectsTierCeilingsAndHandlesNonFiniteValues() {
        assertThat(
                        CatalogLookupService.combineHybridScore(
                                CatalogLookupService.SCORE_PARTIAL_CAPABILITY_KEY, 1.0))
                .isEqualTo(CatalogLookupService.SCORE_ALL_TOKENS_ITEM_NAME - 1);
        assertThat(
                        CatalogLookupService.combineHybridScore(
                                CatalogLookupService.SCORE_ALL_TOKENS_ITEM_NAME, 1.0))
                .isEqualTo(CatalogLookupService.SCORE_EXACT_CAPABILITY_KEY - 1);
        assertThat(
                        CatalogLookupService.combineHybridScore(
                                CatalogLookupService.SCORE_EXACT_CAPABILITY_KEY, 1.0))
                .isEqualTo(CatalogLookupService.SCORE_EXACT_CAPABILITY_KEY);
        assertThat(CatalogLookupService.combineHybridScore(0, Double.NaN)).isZero();
        assertThat(CatalogLookupService.combineHybridScore(0, Double.POSITIVE_INFINITY)).isZero();
        assertThat(
                        CatalogLookupService.combineHybridScore(
                                CatalogLookupService.SCORE_PARTIAL_ITEM_NAME, Double.NaN))
                .isEqualTo(CatalogLookupService.SCORE_PARTIAL_ITEM_NAME);
        assertThat(CatalogLookupService.combineHybridScore(0, 2.5))
                .isEqualTo(CatalogLookupService.MAX_VECTOR_ONLY_SCORE);
    }

    @Test
    void lookupByItemIdUsesTargetedQueriesWithoutFindAll() throws Exception {
        CatalogItem notebook =
                withId(
                        new CatalogItem(
                                "Notebook Dell",
                                ItemCategory.HARDWARE,
                                "laptop",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        10L);
        CatalogItem jira =
                withId(
                        new CatalogItem(
                                "Jira Software",
                                ItemCategory.SAAS,
                                "project_management",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        20L);
        Supplier dell = withId(new Supplier("Dell", SupplierStatus.ACTIVE), 1L);
        Quote q = new Quote(dell, notebook, "Notebook Dell", new BigDecimal("3500.00"), 4);
        InternalInventory hw =
                new InternalInventory(10L, "laptop", InventoryType.HARDWARE_STOCK, 3, "almox-a");
        InternalInventory pool =
                new InternalInventory(
                        20L, "project_management", InventoryType.SAAS_LICENSE_POOL, 6, "pool-a");

        when(catalogItemRepository.findById(10L)).thenReturn(Optional.of(notebook));
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(10L, SupplierStatus.ACTIVE))
                .thenReturn(List.of(q));
        when(inventoryRepository.findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                        10L, InventoryType.HARDWARE_STOCK, 0))
                .thenReturn(List.of(hw));

        when(catalogItemRepository.findById(20L)).thenReturn(Optional.of(jira));
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(20L, SupplierStatus.ACTIVE))
                .thenReturn(List.of());
        when(inventoryRepository.findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
                        "project_management", InventoryType.SAAS_LICENSE_POOL, 0))
                .thenReturn(List.of(pool));

        assertThat(service.lookupByItemId(null)).isEmpty();
        Optional<CatalogLookupResponse> hwResp = service.lookupByItemId(10L);
        assertThat(hwResp).isPresent();
        assertThat(hwResp.get().referenceUnitPrice()).isEqualByComparingTo("3500.00");
        assertThat(hwResp.get().activeQuotesCount()).isEqualTo(1L);
        assertThat(hwResp.get().availableInternalQuantity()).isEqualTo(3);

        Optional<CatalogLookupResponse> saasResp = service.lookupByItemId(20L);
        assertThat(saasResp).isPresent();
        assertThat(saasResp.get().availableInternalQuantity()).isEqualTo(6);

        verify(catalogItemRepository, never()).findAll();
        verify(quoteRepository, never()).findAllBySupplierStatus(SupplierStatus.ACTIVE);
        verify(inventoryRepository, never()).findAll();
    }

    @Test
    void catalogSnapshotCachesOnlyMetadataAndReflectsInfosecExpiryAtUtcMidnight() throws Exception {
        AtomicReference<Instant> nowRef =
                new AtomicReference<>(Instant.parse("2026-12-28T23:59:59Z"));
        Clock mutableClock =
                new Clock() {
                    @Override
                    public ZoneOffset getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(java.time.ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        return nowRef.get();
                    }
                };
        CatalogLookupService svc =
                new CatalogLookupService(
                        catalogItemRepository,
                        supplierRepository,
                        quoteRepository,
                        inventoryRepository,
                        new PolicyService(),
                        mutableClock);

        CatalogItem crm =
                withId(
                        new CatalogItem(
                                "CRM Corporativo",
                                ItemCategory.SAAS,
                                "crm",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        50L);
        Supplier expiringToday =
                withId(
                        new Supplier(
                                "Vendor Expiring",
                                SupplierStatus.ACTIVE,
                                true,
                                LocalDate.of(2026, 12, 28),
                                true),
                        1L);
        Quote q = new Quote(expiringToday, crm, "CRM Corporativo", new BigDecimal("200.00"), 2);

        when(catalogItemRepository.findAll()).thenReturn(List.of(crm));
        when(quoteRepository.findByCatalogItemIdAndSupplierStatus(50L, SupplierStatus.ACTIVE))
                .thenReturn(List.of(q));
        when(inventoryRepository
                        .findByCapabilityKeyInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Set.of("crm"), InventoryType.SAAS_LICENSE_POOL, 0))
                .thenReturn(List.of());

        // Before UTC midnight: compliant reference price present
        List<CatalogLookupResponse> beforeMidnight = svc.listCatalog(null);
        assertThat(beforeMidnight.getFirst().referenceUnitPrice()).isEqualByComparingTo("200.00");

        // Advance 2 seconds into 2026-12-29T00:00:01Z (well within 60s metadata TTL!)
        nowRef.set(Instant.parse("2026-12-29T00:00:01Z"));
        List<CatalogLookupResponse> afterMidnight = svc.listCatalog(null);
        assertThat(afterMidnight.getFirst().referenceUnitPrice()).isNull();
        assertThat(afterMidnight.getFirst().activeQuotesCount()).isEqualTo(1L);

        // CatalogItem metadata was reused from snapshot (single findAll call)
        verify(catalogItemRepository, times(1)).findAll();
    }

    @Test
    void catalogSnapshotInvalidatesAndExpiresAfterTtl() throws Exception {
        AtomicReference<Instant> nowRef =
                new AtomicReference<>(Instant.parse("2026-12-28T12:00:00Z"));
        Clock mutableClock =
                new Clock() {
                    @Override
                    public ZoneOffset getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(java.time.ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        return nowRef.get();
                    }
                };
        CatalogLookupService svc =
                new CatalogLookupService(
                        catalogItemRepository,
                        supplierRepository,
                        quoteRepository,
                        inventoryRepository,
                        new PolicyService(),
                        mutableClock);

        CatalogItem item1 =
                withId(
                        new CatalogItem(
                                "Monitor 27",
                                ItemCategory.HARDWARE,
                                "display",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        1L);
        CatalogItem item2 =
                withId(
                        new CatalogItem(
                                "Webcam 4K",
                                ItemCategory.PERIPHERAL,
                                "webcam",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        2L);

        when(catalogItemRepository.findAll())
                .thenReturn(List.of(item1))
                .thenReturn(List.of(item1, item2))
                .thenReturn(List.of(item1, item2));
        when(quoteRepository.findAllBySupplierStatus(SupplierStatus.ACTIVE)).thenReturn(List.of());
        when(inventoryRepository
                        .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Mockito.anyCollection(),
                                Mockito.eq(InventoryType.HARDWARE_STOCK),
                                Mockito.eq(0)))
                .thenReturn(List.of());

        assertThat(svc.listCatalog(null)).hasSize(1);
        assertThat(svc.listCatalog(null)).hasSize(1);
        verify(catalogItemRepository, times(1)).findAll();

        svc.invalidateCatalogCache();
        assertThat(svc.listCatalog(null)).hasSize(2);
        verify(catalogItemRepository, times(2)).findAll();

        nowRef.set(Instant.parse("2026-12-28T12:01:01Z"));
        assertThat(svc.listCatalog(null)).hasSize(2);
        verify(catalogItemRepository, times(3)).findAll();
    }

    @Test
    void catalogSnapshotPreventsLostInvalidationDuringConcurrentReload() throws Exception {
        CatalogItem staleItem =
                withId(
                        new CatalogItem(
                                "Item Antigo",
                                ItemCategory.HARDWARE,
                                "old_cap",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        1L);
        CatalogItem freshItem =
                withId(
                        new CatalogItem(
                                "Item Novo Commitado",
                                ItemCategory.HARDWARE,
                                "new_cap",
                                BillingCycle.ONE_TIME,
                                DataClassification.INTERNAL,
                                true),
                        2L);

        CountDownLatch readerEnteredFindAll = new CountDownLatch(1);
        CountDownLatch allowReaderToFinish = new CountDownLatch(1);
        AtomicInteger findAllCalls = new AtomicInteger(0);

        when(catalogItemRepository.findAll())
                .thenAnswer(
                        inv -> {
                            int call = findAllCalls.incrementAndGet();
                            if (call == 1) {
                                readerEnteredFindAll.countDown();
                                allowReaderToFinish.await(5, TimeUnit.SECONDS);
                                return List.of(staleItem);
                            }
                            return List.of(staleItem, freshItem);
                        });
        when(quoteRepository.findAllBySupplierStatus(SupplierStatus.ACTIVE)).thenReturn(List.of());
        when(inventoryRepository
                        .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                Mockito.anyCollection(),
                                Mockito.eq(InventoryType.HARDWARE_STOCK),
                                Mockito.eq(0)))
                .thenReturn(List.of());

        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<List<CatalogLookupResponse>> firstRead =
                    executor.submit(() -> service.listCatalog(null));

            assertThat(readerEnteredFindAll.await(5, TimeUnit.SECONDS)).isTrue();
            // Writer commits and invalidates while reader #1 is still in-flight with stale data
            service.invalidateCatalogCache();
            allowReaderToFinish.countDown();

            assertThat(firstRead.get(5, TimeUnit.SECONDS))
                    .extracting(CatalogLookupResponse::itemName)
                    .containsExactly("Item Antigo");
        }

        // Next read MUST NOT see stale snapshot published by reader #1
        List<CatalogLookupResponse> subsequentRead = service.listCatalog(null);
        assertThat(subsequentRead)
                .extracting(CatalogLookupResponse::itemName)
                .containsExactly("Item Antigo", "Item Novo Commitado");
        verify(catalogItemRepository, times(2)).findAll();
    }

    private static <T> T withId(T entity, Long id) throws Exception {
        Field idField = entity.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(entity, id);
        return entity;
    }
}
