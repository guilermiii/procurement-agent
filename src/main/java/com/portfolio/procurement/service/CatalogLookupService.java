package com.portfolio.procurement.service;

import com.portfolio.procurement.dto.CatalogLookupResponse;
import com.portfolio.procurement.dto.SupplierLookupResponse;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.model.ExpenseType;
import com.portfolio.procurement.model.InternalInventory;
import com.portfolio.procurement.model.ItemCategory;
import com.portfolio.procurement.model.Quote;
import com.portfolio.procurement.model.Supplier;
import com.portfolio.procurement.model.SupplierStatus;
import com.portfolio.procurement.repository.CatalogItemRepository;
import com.portfolio.procurement.repository.InternalInventoryRepository;
import com.portfolio.procurement.repository.QuoteRepository;
import com.portfolio.procurement.repository.SupplierRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CatalogLookupService {

    private final CatalogItemRepository catalogItemRepository;
    private final SupplierRepository supplierRepository;
    private final QuoteRepository quoteRepository;
    private final InternalInventoryRepository inventoryRepository;
    private final PolicyService policyService;
    private final Clock clock;

    public CatalogLookupService(
            CatalogItemRepository catalogItemRepository,
            SupplierRepository supplierRepository,
            QuoteRepository quoteRepository,
            InternalInventoryRepository inventoryRepository,
            PolicyService policyService,
            Clock clock) {
        this.catalogItemRepository = catalogItemRepository;
        this.supplierRepository = supplierRepository;
        this.quoteRepository = quoteRepository;
        this.inventoryRepository = inventoryRepository;
        this.policyService = policyService;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<CatalogLookupResponse> listCatalog(String query) {
        String normalizedQuery = normalizeQuery(query);
        Map<Long, BigDecimal> minPriceByItemId = new HashMap<>();
        Map<Long, Long> activeQuotesByItemId = new HashMap<>();

        for (Quote quote : quoteRepository.findAllBySupplierStatus(SupplierStatus.ACTIVE)) {
            Long itemId = quote.getCatalogItem().getId();
            if (itemId == null) {
                continue;
            }
            activeQuotesByItemId.merge(itemId, 1L, Long::sum);
            minPriceByItemId.merge(
                    itemId,
                    quote.getUnitPrice(),
                    (existing, candidate) ->
                            candidate.compareTo(existing) < 0 ? candidate : existing);
        }

        Map<Long, Integer> stockByItemId = new HashMap<>();
        for (InternalInventory inv : inventoryRepository.findAll()) {
            Long itemId = inv.getCatalogItemId();
            int qty = inv.getAvailableQuantity() != null ? inv.getAvailableQuantity() : 0;
            if (itemId != null && qty > 0) {
                stockByItemId.merge(itemId, qty, Integer::sum);
            }
        }

        return catalogItemRepository.findAll().stream()
                .filter(item -> matchesCatalogQuery(item, normalizedQuery))
                .sorted(
                        Comparator.comparing(
                                        (CatalogItem c) -> c.getItemName().toLowerCase(Locale.ROOT))
                                .thenComparing(
                                        CatalogItem::getId,
                                        Comparator.nullsLast(Comparator.naturalOrder())))
                .map(
                        item -> {
                            Long itemId = item.getId();
                            BigDecimal referencePrice =
                                    itemId != null ? minPriceByItemId.get(itemId) : null;
                            long activeQuotes =
                                    itemId != null
                                            ? activeQuotesByItemId.getOrDefault(itemId, 0L)
                                            : 0L;
                            int internalStock =
                                    itemId != null ? stockByItemId.getOrDefault(itemId, 0) : 0;
                            ExpenseType expenseType =
                                    resolveReferenceExpenseType(item.getCategory(), referencePrice);
                            return new CatalogLookupResponse(
                                    itemId,
                                    item.getItemName(),
                                    item.getCategory(),
                                    item.getCapabilityKey(),
                                    item.getBillingCycle(),
                                    item.getDataClassification(),
                                    item.isSanctioned(),
                                    referencePrice,
                                    expenseType,
                                    internalStock,
                                    activeQuotes);
                        })
                .toList();
    }

    @Transactional(readOnly = true)
    public List<SupplierLookupResponse> listSuppliers(String query, SupplierStatus status) {
        String normalizedQuery = normalizeQuery(query);
        LocalDate todayUtc = LocalDate.now(clock);
        Map<Long, Long> quotesBySupplierId = new HashMap<>();
        for (Object[] row : quoteRepository.countQuotesGroupedBySupplier()) {
            if (row[0] instanceof Number supplierId && row[1] instanceof Number count) {
                quotesBySupplierId.put(supplierId.longValue(), count.longValue());
            }
        }

        return supplierRepository.findAll().stream()
                .filter(s -> status == null || s.getStatus() == status)
                .filter(s -> matchesSupplierQuery(s, normalizedQuery))
                .sorted(
                        Comparator.comparing((Supplier s) -> s.getName().toLowerCase(Locale.ROOT))
                                .thenComparing(
                                        Supplier::getId,
                                        Comparator.nullsLast(Comparator.naturalOrder())))
                .map(
                        s ->
                                new SupplierLookupResponse(
                                        s.getId(),
                                        s.getName(),
                                        s.getStatus(),
                                        s.isInfosecCertified(),
                                        s.getInfosecExpiresAt(),
                                        s.isDpaSigned(),
                                        isInfosecCertValid(s, todayUtc),
                                        s.getId() != null
                                                ? quotesBySupplierId.getOrDefault(s.getId(), 0L)
                                                : 0L))
                .toList();
    }

    public boolean isInfosecCertValid(Supplier supplier, LocalDate todayUtc) {
        return supplier.isInfosecCertified()
                && supplier.getInfosecExpiresAt() != null
                && !supplier.getInfosecExpiresAt().isBefore(todayUtc);
    }

    private ExpenseType resolveReferenceExpenseType(
            ItemCategory category, BigDecimal referencePrice) {
        if (referencePrice != null) {
            return policyService.classifyExpenseType(category, referencePrice);
        }
        return category == ItemCategory.HARDWARE ? null : ExpenseType.OPEX;
    }

    private String normalizeQuery(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        return query.trim().toLowerCase(Locale.ROOT);
    }

    private boolean matchesCatalogQuery(CatalogItem item, String normalizedQuery) {
        if (normalizedQuery == null) {
            return true;
        }
        return item.getItemName().toLowerCase(Locale.ROOT).contains(normalizedQuery)
                || item.getCapabilityKey().toLowerCase(Locale.ROOT).contains(normalizedQuery);
    }

    private boolean matchesSupplierQuery(Supplier supplier, String normalizedQuery) {
        if (normalizedQuery == null) {
            return true;
        }
        return supplier.getName().toLowerCase(Locale.ROOT).contains(normalizedQuery);
    }
}
