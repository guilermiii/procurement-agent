package com.portfolio.procurement.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateCatalogItemRequest;
import com.portfolio.procurement.dto.CreateQuoteRequest;
import com.portfolio.procurement.dto.CreateSupplierRequest;
import com.portfolio.procurement.dto.QuoteManagementResponse;
import com.portfolio.procurement.dto.SupplierLookupResponse;
import com.portfolio.procurement.dto.UpdateQuoteRequest;
import com.portfolio.procurement.dto.UpdateSupplierRequest;
import com.portfolio.procurement.model.BillingCycle;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.DataClassification;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.CatalogItemRepository;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@ExtendWith(MockitoExtension.class)
class MasterDataAdminServiceTest {

    @Mock private SupplierRepository supplierRepository;
    @Mock private CatalogItemRepository catalogItemRepository;
    @Mock private QuoteRepository quoteRepository;
    @Mock private CatalogEmbeddingIndexService embeddingIndexService;

    private CatalogLookupService lookupService;
    private MasterDataAdminService service;

    @BeforeEach
    void setUp() {
        Clock fixedClock = Clock.fixed(Instant.parse("2026-12-28T12:00:00Z"), ZoneOffset.UTC);
        PolicyService policyService = new PolicyService();
        lookupService =
                spy(
                        new CatalogLookupService(
                                catalogItemRepository,
                                supplierRepository,
                                quoteRepository,
                                null,
                                policyService,
                                fixedClock));
        service =
                new MasterDataAdminService(
                        supplierRepository,
                        catalogItemRepository,
                        quoteRepository,
                        policyService,
                        lookupService,
                        embeddingIndexService,
                        fixedClock);
    }

    @Test
    void createsSupplierAndComputesInfosecValidity() {
        CreateSupplierRequest req =
                new CreateSupplierRequest(
                        "  Acme Cloud  ",
                        SupplierStatus.ACTIVE,
                        true,
                        LocalDate.of(2027, 6, 30),
                        true);
        when(supplierRepository.findByNameIgnoreCase("Acme Cloud")).thenReturn(Optional.empty());
        when(supplierRepository.save(any(Supplier.class)))
                .thenAnswer(
                        inv -> {
                            Supplier s = inv.getArgument(0);
                            return withId(s, 10L);
                        });

        SupplierLookupResponse created = service.createSupplier(req, "director");

        assertThat(created.id()).isEqualTo(10L);
        assertThat(created.name()).isEqualTo("Acme Cloud");
        assertThat(created.status()).isEqualTo(SupplierStatus.ACTIVE);
        assertThat(created.infosecValid()).isTrue();
        assertThat(created.quotesCount()).isZero();
    }

    @Test
    void rejectsDuplicateSupplierNameWithConflict() throws Exception {
        Supplier existing = withId(new Supplier("Dell", SupplierStatus.ACTIVE), 1L);
        when(supplierRepository.findByNameIgnoreCase("Dell")).thenReturn(Optional.of(existing));

        assertThatThrownBy(
                        () ->
                                service.createSupplier(
                                        new CreateSupplierRequest(
                                                "Dell", SupplierStatus.ACTIVE, true, null, true),
                                        "admin"))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void updatesSupplierStatusAndComplianceAndRejectsDuplicateRename() throws Exception {
        Supplier existing =
                withId(
                        new Supplier(
                                "Acme",
                                SupplierStatus.ACTIVE,
                                true,
                                LocalDate.of(2027, 1, 1),
                                true),
                        5L);
        Supplier other = withId(new Supplier("Other Corp", SupplierStatus.ACTIVE), 6L);
        when(supplierRepository.findById(5L)).thenReturn(Optional.of(existing));
        when(supplierRepository.findByNameIgnoreCase("Other Corp")).thenReturn(Optional.of(other));
        when(supplierRepository.save(any(Supplier.class))).thenAnswer(inv -> inv.getArgument(0));
        when(quoteRepository.countBySupplierId(5L)).thenReturn(2L);

        assertThatThrownBy(
                        () ->
                                service.updateSupplier(
                                        5L,
                                        new UpdateSupplierRequest(
                                                "Other Corp", null, null, null, false, null),
                                        "admin"))
                .isInstanceOf(ConflictException.class);

        assertThatThrownBy(
                        () ->
                                service.updateSupplier(
                                        5L,
                                        new UpdateSupplierRequest(
                                                "   ", null, null, null, false, null),
                                        "admin"))
                .isInstanceOf(UnprocessableEntityException.class);

        SupplierLookupResponse updated =
                service.updateSupplier(
                        5L,
                        new UpdateSupplierRequest(
                                "Acme Renamed",
                                SupplierStatus.BLOCKED,
                                true,
                                LocalDate.of(2026, 12, 1),
                                false,
                                false),
                        "admin");

        assertThat(updated.name()).isEqualTo("Acme Renamed");
        assertThat(updated.status()).isEqualTo(SupplierStatus.BLOCKED);
        assertThat(updated.infosecValid()).isFalse();
        assertThat(updated.dpaSigned()).isFalse();
        assertThat(updated.quotesCount()).isEqualTo(2L);

        SupplierLookupResponse cleared =
                service.updateSupplier(
                        5L, new UpdateSupplierRequest(null, null, null, null, true, null), "admin");
        assertThat(cleared.infosecExpiresAt()).isNull();
        assertThat(cleared.infosecValid()).isFalse();
    }

    @Test
    void rejectsDuplicateQuoteMissingResourcesAndInvalidPricing() throws Exception {
        Supplier supplier = withId(new Supplier("Dell", SupplierStatus.ACTIVE), 1L);
        CatalogItem item =
                withId(
                        new CatalogItem(
                                "Monitor",
                                ItemCategory.PERIPHERAL,
                                "display",
                                BillingCycle.ONE_TIME,
                                DataClassification.PUBLIC,
                                true),
                        2L);
        Quote existing =
                withId(new Quote(supplier, item, "Monitor", new BigDecimal("1000.00"), 3), 9L);

        when(supplierRepository.findById(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(
                        () ->
                                service.updateSupplier(
                                        99L,
                                        new UpdateSupplierRequest(
                                                null,
                                                SupplierStatus.BLOCKED,
                                                null,
                                                null,
                                                false,
                                                null),
                                        "admin"))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(
                        () ->
                                service.createSupplierQuote(
                                        99L,
                                        new CreateQuoteRequest(2L, new BigDecimal("100.00"), 1),
                                        "admin"))
                .isInstanceOf(ResourceNotFoundException.class);

        when(supplierRepository.findById(1L)).thenReturn(Optional.of(supplier));
        when(catalogItemRepository.findById(88L)).thenReturn(Optional.empty());
        assertThatThrownBy(
                        () ->
                                service.createSupplierQuote(
                                        1L,
                                        new CreateQuoteRequest(88L, new BigDecimal("100.00"), 1),
                                        "admin"))
                .isInstanceOf(ResourceNotFoundException.class);

        when(catalogItemRepository.findById(2L)).thenReturn(Optional.of(item));
        assertThatThrownBy(
                        () ->
                                service.createSupplierQuote(
                                        1L,
                                        new CreateQuoteRequest(2L, BigDecimal.ZERO, 1),
                                        "admin"))
                .isInstanceOf(UnprocessableEntityException.class);
        assertThatThrownBy(
                        () ->
                                service.createSupplierQuote(
                                        1L,
                                        new CreateQuoteRequest(2L, new BigDecimal("10.00"), -1),
                                        "admin"))
                .isInstanceOf(UnprocessableEntityException.class);

        when(quoteRepository.findBySupplierIdAndCatalogItemId(1L, 2L))
                .thenReturn(Optional.of(existing));
        assertThatThrownBy(
                        () ->
                                service.createSupplierQuote(
                                        1L,
                                        new CreateQuoteRequest(2L, new BigDecimal("900.00"), 2),
                                        "admin"))
                .isInstanceOf(ConflictException.class);

        // Cross-supplier IDOR check: quote 9 does not belong to supplier 5
        when(quoteRepository.findByIdAndSupplierId(9L, 5L)).thenReturn(Optional.empty());
        assertThatThrownBy(
                        () ->
                                service.updateSupplierQuote(
                                        5L,
                                        9L,
                                        new UpdateQuoteRequest(new BigDecimal("500.00"), 1),
                                        "admin"))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createsCatalogItemAndRejectsDuplicate() throws Exception {
        CreateCatalogItemRequest req =
                new CreateCatalogItemRequest(
                        "  Figma Pro  ",
                        ItemCategory.SAAS,
                        "ui-design",
                        BillingCycle.MONTHLY,
                        DataClassification.CONFIDENTIAL,
                        true);
        when(catalogItemRepository.findByNormalizedItemName("Figma Pro"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.save(any(CatalogItem.class)))
                .thenAnswer(inv -> withId(inv.getArgument(0), 22L));

        CatalogLookupResponse created = service.createCatalogItem(req, "admin");
        assertThat(created.id()).isEqualTo(22L);
        assertThat(created.itemName()).isEqualTo("Figma Pro");
        assertThat(created.sanctioned()).isTrue();

        CatalogItem existing =
                withId(
                        new CatalogItem(
                                "Figma Pro",
                                ItemCategory.SAAS,
                                "ui-design",
                                BillingCycle.MONTHLY,
                                DataClassification.CONFIDENTIAL,
                                true),
                        22L);
        when(catalogItemRepository.findByNormalizedItemName("Figma Pro"))
                .thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.createCatalogItem(req, "admin"))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void createsAndUpdatesQuoteWithDeterministicAnnualTcvAndInfosecEligibility() throws Exception {
        Supplier supplier =
                withId(
                        new Supplier(
                                "Cloud Co",
                                SupplierStatus.ACTIVE,
                                true,
                                LocalDate.of(2027, 12, 31),
                                false),
                        3L);
        CatalogItem saasPii =
                withId(
                        new CatalogItem(
                                "CRM PII",
                                ItemCategory.SAAS,
                                "crm",
                                BillingCycle.MONTHLY,
                                DataClassification.RESTRICTED_PII,
                                true),
                        11L);

        when(supplierRepository.findById(3L)).thenReturn(Optional.of(supplier));
        when(catalogItemRepository.findById(11L)).thenReturn(Optional.of(saasPii));
        when(quoteRepository.findBySupplierIdAndCatalogItemId(3L, 11L))
                .thenReturn(Optional.empty());
        when(quoteRepository.save(any(Quote.class)))
                .thenAnswer(inv -> withId(inv.getArgument(0), 44L));

        QuoteManagementResponse created =
                service.createSupplierQuote(
                        3L, new CreateQuoteRequest(11L, new BigDecimal("250.00"), 5), "director");

        assertThat(created.id()).isEqualTo(44L);
        assertThat(created.annualTcv()).isEqualByComparingTo("3000.00");
        assertThat(created.infosecEligible()).isFalse();

        Quote savedQuote =
                withId(new Quote(supplier, saasPii, "CRM PII", new BigDecimal("250.00"), 5), 44L);
        when(quoteRepository.findByIdAndSupplierId(44L, 3L)).thenReturn(Optional.of(savedQuote));
        supplier.updateCompliance(true, LocalDate.of(2027, 12, 31), true);

        QuoteManagementResponse updated =
                service.updateSupplierQuote(
                        3L, 44L, new UpdateQuoteRequest(new BigDecimal("300.00"), 2), "director");

        assertThat(updated.unitPrice()).isEqualByComparingTo("300.00");
        assertThat(updated.annualTcv()).isEqualByComparingTo("3600.00");
        assertThat(updated.deliveryDays()).isEqualTo(2);
        assertThat(updated.infosecEligible()).isTrue();
    }

    @Test
    void listsSupplierQuotesOrThrows404WhenSupplierMissing() throws Exception {
        when(supplierRepository.findById(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.listSupplierQuotes(99L))
                .isInstanceOf(ResourceNotFoundException.class);

        Supplier supplier = withId(new Supplier("Dell", SupplierStatus.ACTIVE), 1L);
        CatalogItem item =
                withId(
                        new CatalogItem(
                                "Monitor",
                                ItemCategory.PERIPHERAL,
                                "display",
                                BillingCycle.ONE_TIME,
                                DataClassification.PUBLIC,
                                true),
                        2L);
        Quote q = withId(new Quote(supplier, item, "Monitor", new BigDecimal("1200.00"), 3), 7L);
        when(supplierRepository.findById(1L)).thenReturn(Optional.of(supplier));
        when(quoteRepository.findBySupplierIdWithCatalogItem(1L)).thenReturn(List.of(q));

        List<QuoteManagementResponse> quotes = service.listSupplierQuotes(1L);
        assertThat(quotes).hasSize(1);
        assertThat(quotes.getFirst().annualTcv()).isEqualByComparingTo("1200.00");
        assertThat(quotes.getFirst().infosecEligible()).isTrue();
    }

    @Test
    void createCatalogItemInvalidatesImmediatelyWhenNoTransactionSynchronizationIsActive()
            throws Exception {
        CreateCatalogItemRequest req =
                new CreateCatalogItemRequest(
                        "Miro Enterprise",
                        ItemCategory.SAAS,
                        "whiteboard",
                        BillingCycle.MONTHLY,
                        DataClassification.INTERNAL,
                        true);
        when(catalogItemRepository.findByNormalizedItemName("Miro Enterprise"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.save(any(CatalogItem.class)))
                .thenAnswer(inv -> withId(inv.getArgument(0), 33L));

        service.createCatalogItem(req, "admin");

        verify(lookupService, times(1)).invalidateCatalogCache();
    }

    @Test
    void createCatalogItemDefersCacheInvalidationUntilAfterCommitAndSkipsOnRollback()
            throws Exception {
        CreateCatalogItemRequest req =
                new CreateCatalogItemRequest(
                        "Notion Business",
                        ItemCategory.SAAS,
                        "docs",
                        BillingCycle.MONTHLY,
                        DataClassification.INTERNAL,
                        true);
        when(catalogItemRepository.findByNormalizedItemName("Notion Business"))
                .thenReturn(Optional.empty());
        when(catalogItemRepository.save(any(CatalogItem.class)))
                .thenAnswer(inv -> withId(inv.getArgument(0), 34L));

        // 1) Commit path: only invalidate in afterCommit()
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.createCatalogItem(req, "admin");
            verify(lookupService, never()).invalidateCatalogCache();

            for (TransactionSynchronization sync :
                    TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCommit();
            }
            verify(lookupService, times(1)).invalidateCatalogCache();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        // 2) Rollback path: never invalidate
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.createCatalogItem(req, "admin");
            for (TransactionSynchronization sync :
                    TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
            verify(lookupService, times(1)).invalidateCatalogCache();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private static <T> T withId(T entity, Long id) throws Exception {
        Field idField = entity.getClass().getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(entity, id);
        return entity;
    }
}
