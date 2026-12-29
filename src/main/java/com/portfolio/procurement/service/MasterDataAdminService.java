package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.CreateCatalogItemRequest;
import com.portfolio.procurement.dto.CreateQuoteRequest;
import com.portfolio.procurement.dto.CreateSupplierRequest;
import com.portfolio.procurement.dto.QuoteManagementResponse;
import com.portfolio.procurement.dto.SupplierLookupResponse;
import com.portfolio.procurement.dto.UpdateQuoteRequest;
import com.portfolio.procurement.dto.UpdateSupplierRequest;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.repository.SupplierRepository;
import com.portfolio.procurement.rules.BusinessRule;
import com.portfolio.procurement.rules.RuleCode;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@BusinessRule(
        id = "RN-18",
        title = "Governanca RBAC de cadastros mestres",
        phase = "MASTER_DATA",
        summary =
                "Escrita restrita a IT_DIRECTOR/ADMIN sem DELETE fisico; duplicidade -> 409 e dominio invalido -> 422.",
        codes = {
            RuleCode.INVALID_SUPPLIER_NAME,
            RuleCode.INVALID_QUOTE_PRICE,
            RuleCode.INVALID_DELIVERY_DAYS
        })
public class MasterDataAdminService {

    private static final Logger log = LoggerFactory.getLogger(MasterDataAdminService.class);

    private final SupplierRepository supplierRepository;
    private final CatalogItemRepository catalogItemRepository;
    private final QuoteRepository quoteRepository;
    private final PolicyService policyService;
    private final CatalogLookupService lookupService;
    private final CatalogEmbeddingIndexService embeddingIndexService;
    private final Clock clock;

    public MasterDataAdminService(
            SupplierRepository supplierRepository,
            CatalogItemRepository catalogItemRepository,
            QuoteRepository quoteRepository,
            PolicyService policyService,
            CatalogLookupService lookupService,
            CatalogEmbeddingIndexService embeddingIndexService,
            Clock clock) {
        this.supplierRepository = supplierRepository;
        this.catalogItemRepository = catalogItemRepository;
        this.quoteRepository = quoteRepository;
        this.policyService = policyService;
        this.lookupService = lookupService;
        this.embeddingIndexService = embeddingIndexService;
        this.clock = clock;
    }

    @Transactional
    public SupplierLookupResponse createSupplier(CreateSupplierRequest request, String actor) {
        String cleanName = request.name().trim();
        supplierRepository
                .findByNameIgnoreCase(cleanName)
                .ifPresent(
                        existing -> {
                            throw new ConflictException(
                                    "Ja existe fornecedor cadastrado com o nome: " + cleanName);
                        });
        Supplier saved =
                supplierRepository.save(
                        new Supplier(
                                cleanName,
                                request.status(),
                                request.infosecCertified(),
                                request.infosecExpiresAt(),
                                request.dpaSigned()));
        log.info(
                "Supplier created id={} name={} status={} actor={}",
                saved.getId(),
                sanitizeForLog(saved.getName()),
                saved.getStatus(),
                sanitizeForLog(actor));
        return toSupplierResponse(saved, 0L);
    }

    @Transactional
    public SupplierLookupResponse updateSupplier(
            Long supplierId, UpdateSupplierRequest request, String actor) {
        Supplier supplier =
                supplierRepository
                        .findById(supplierId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Fornecedor nao encontrado: " + supplierId));

        if (request.name() != null) {
            if (request.name().isBlank()) {
                throw new UnprocessableEntityException(
                        RuleCode.INVALID_SUPPLIER_NAME.code(),
                        "O nome do fornecedor nao pode ser vazio.");
            }
            String cleanName = request.name().trim();
            supplierRepository
                    .findByNameIgnoreCase(cleanName)
                    .filter(existing -> !existing.getId().equals(supplierId))
                    .ifPresent(
                            existing -> {
                                throw new ConflictException(
                                        "Ja existe fornecedor cadastrado com o nome: " + cleanName);
                            });
            supplier.setName(cleanName);
        }
        if (request.status() != null) {
            supplier.setStatus(request.status());
        }
        boolean infosecCertified =
                request.infosecCertified() != null
                        ? request.infosecCertified()
                        : supplier.isInfosecCertified();
        LocalDate infosecExpiresAt =
                Boolean.TRUE.equals(request.clearInfosecExpiresAt())
                        ? null
                        : (request.infosecExpiresAt() != null
                                ? request.infosecExpiresAt()
                                : supplier.getInfosecExpiresAt());
        boolean dpaSigned =
                request.dpaSigned() != null ? request.dpaSigned() : supplier.isDpaSigned();
        supplier.updateCompliance(infosecCertified, infosecExpiresAt, dpaSigned);

        Supplier saved = supplierRepository.save(supplier);
        long quotesCount = quoteRepository.countBySupplierId(supplierId);
        log.info(
                "Supplier updated id={} status={} infosec={} dpa={} actor={}",
                saved.getId(),
                saved.getStatus(),
                saved.isInfosecCertified(),
                saved.isDpaSigned(),
                sanitizeForLog(actor));
        return toSupplierResponse(saved, quotesCount);
    }

    @Transactional
    public CatalogLookupResponse createCatalogItem(CreateCatalogItemRequest request, String actor) {
        String cleanName = request.itemName().trim();
        String cleanCapability = request.capabilityKey().trim();
        catalogItemRepository
                .findByNormalizedItemName(cleanName)
                .ifPresent(
                        existing -> {
                            throw new ConflictException(
                                    "Ja existe item de catalogo com o nome: " + cleanName);
                        });
        CatalogItem saved =
                catalogItemRepository.save(
                        new CatalogItem(
                                cleanName,
                                request.category(),
                                cleanCapability,
                                request.billingCycle(),
                                request.dataClassification(),
                                request.sanctioned()));
        scheduleCatalogCacheInvalidation();
        scheduleEmbeddingIndex(saved.getId());
        log.info(
                "Catalog item created id={} itemName={} category={} sanctioned={} actor={}",
                saved.getId(),
                sanitizeForLog(saved.getItemName()),
                saved.getCategory(),
                saved.isSanctioned(),
                sanitizeForLog(actor));
        ExpenseType expenseType =
                saved.getCategory() == ItemCategory.HARDWARE ? null : ExpenseType.OPEX;
        return new CatalogLookupResponse(
                saved.getId(),
                saved.getItemName(),
                saved.getCategory(),
                saved.getCapabilityKey(),
                saved.getBillingCycle(),
                saved.getDataClassification(),
                saved.isSanctioned(),
                null,
                expenseType,
                0,
                0L);
    }

    @Transactional(readOnly = true)
    public List<QuoteManagementResponse> listSupplierQuotes(Long supplierId) {
        Supplier supplier =
                supplierRepository
                        .findById(supplierId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Fornecedor nao encontrado: " + supplierId));
        LocalDate todayUtc = LocalDate.now(clock);
        return quoteRepository.findBySupplierIdWithCatalogItem(supplier.getId()).stream()
                .map(q -> toQuoteResponse(q, todayUtc))
                .toList();
    }

    @Transactional
    public QuoteManagementResponse createSupplierQuote(
            Long supplierId, CreateQuoteRequest request, String actor) {
        Supplier supplier =
                supplierRepository
                        .findById(supplierId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Fornecedor nao encontrado: " + supplierId));
        CatalogItem catalogItem =
                catalogItemRepository
                        .findById(request.catalogItemId())
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Item de catalogo nao encontrado: "
                                                        + request.catalogItemId()));
        validateQuotePricing(request.unitPrice(), request.deliveryDays());

        quoteRepository
                .findBySupplierIdAndCatalogItemId(supplierId, request.catalogItemId())
                .ifPresent(
                        existing -> {
                            throw new ConflictException(
                                    "Ja existe cotacao deste fornecedor para o item: "
                                            + catalogItem.getItemName());
                        });

        Quote saved =
                quoteRepository.save(
                        new Quote(
                                supplier,
                                catalogItem,
                                catalogItem.getItemName(),
                                request.unitPrice(),
                                request.deliveryDays()));
        log.info(
                "Quote created id={} supplierId={} catalogItemId={} unitPrice={} deliveryDays={} actor={}",
                saved.getId(),
                supplier.getId(),
                catalogItem.getId(),
                saved.getUnitPrice().toPlainString(),
                saved.getDeliveryDays(),
                sanitizeForLog(actor));
        return toQuoteResponse(saved, LocalDate.now(clock));
    }

    @Transactional
    public QuoteManagementResponse updateSupplierQuote(
            Long supplierId, Long quoteId, UpdateQuoteRequest request, String actor) {
        Quote quote =
                quoteRepository
                        .findByIdAndSupplierId(quoteId, supplierId)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Cotacao nao encontrada para o fornecedor: "
                                                        + quoteId));
        BigDecimal nextPrice =
                request.unitPrice() != null ? request.unitPrice() : quote.getUnitPrice();
        Integer nextDays =
                request.deliveryDays() != null ? request.deliveryDays() : quote.getDeliveryDays();
        validateQuotePricing(nextPrice, nextDays);

        quote.updatePricing(nextPrice, nextDays);
        Quote saved = quoteRepository.save(quote);
        log.info(
                "Quote updated id={} supplierId={} unitPrice={} deliveryDays={} actor={}",
                saved.getId(),
                saved.getSupplier().getId(),
                saved.getUnitPrice().toPlainString(),
                saved.getDeliveryDays(),
                sanitizeForLog(actor));
        return toQuoteResponse(saved, LocalDate.now(clock));
    }

    private void validateQuotePricing(BigDecimal unitPrice, Integer deliveryDays) {
        if (unitPrice == null || unitPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw new UnprocessableEntityException(
                    RuleCode.INVALID_QUOTE_PRICE.code(),
                    "O preco unitario deve ser maior que zero.");
        }
        if (deliveryDays == null || deliveryDays < 0) {
            throw new UnprocessableEntityException(
                    RuleCode.INVALID_DELIVERY_DAYS.code(),
                    "O prazo de entrega nao pode ser negativo.");
        }
    }

    private SupplierLookupResponse toSupplierResponse(Supplier supplier, long quotesCount) {
        return new SupplierLookupResponse(
                supplier.getId(),
                supplier.getName(),
                supplier.getStatus(),
                supplier.isInfosecCertified(),
                supplier.getInfosecExpiresAt(),
                supplier.isDpaSigned(),
                lookupService.isInfosecCertValid(supplier, LocalDate.now(clock)),
                quotesCount);
    }

    private QuoteManagementResponse toQuoteResponse(Quote quote, LocalDate todayUtc) {
        CatalogItem item = quote.getCatalogItem();
        Supplier supplier = quote.getSupplier();
        BigDecimal annualTcv =
                policyService.calculateTcv(quote.getUnitPrice(), item.getBillingCycle(), 1);
        boolean infosecEligible =
                policyService.isInfosecCompliant(
                        supplier, item.getCategory(), item.getDataClassification(), todayUtc);
        return new QuoteManagementResponse(
                quote.getId(),
                supplier.getId(),
                item.getId(),
                item.getItemName(),
                item.getCategory(),
                item.getBillingCycle(),
                item.getDataClassification(),
                item.isSanctioned(),
                quote.getUnitPrice(),
                annualTcv,
                quote.getDeliveryDays(),
                infosecEligible);
    }

    private void scheduleCatalogCacheInvalidation() {
        if (lookupService == null) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            lookupService.invalidateCatalogCache();
                        }
                    });
        } else {
            lookupService.invalidateCatalogCache();
        }
    }

    private void scheduleEmbeddingIndex(Long catalogItemId) {
        if (embeddingIndexService == null || !embeddingIndexService.isEnabled()) {
            return;
        }
        Runnable task = () -> embeddingIndexService.indexCatalogItemSafely(catalogItemId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            startAsyncEmbeddingIndex(task);
                        }
                    });
        } else {
            startAsyncEmbeddingIndex(task);
        }
    }

    private static void startAsyncEmbeddingIndex(Runnable task) {
        Thread.ofVirtual().name("catalog-embed-", 0).start(task);
    }

    private static String sanitizeForLog(String value) {
        return value == null ? "-" : value.replace('\r', '_').replace('\n', '_');
    }
}
