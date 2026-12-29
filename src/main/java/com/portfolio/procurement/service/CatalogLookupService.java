package com.portfolio.procurement.service;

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
import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CatalogLookupService {

    public static final int DEFAULT_SEARCH_LIMIT = 5;
    public static final int MAX_SEARCH_LIMIT = 10;
    public static final long CATALOG_SNAPSHOT_TTL_MILLIS = 60_000L;
    public static final int SCORE_EXACT_ITEM_NAME = 100;
    public static final int SCORE_EXACT_CAPABILITY_KEY = 85;
    public static final int SCORE_ALL_TOKENS_ITEM_NAME = 70;
    public static final int SCORE_PARTIAL_CAPABILITY_KEY = 60;
    public static final int SCORE_PARTIAL_ITEM_NAME = 50;
    public static final int MAX_VECTOR_ONLY_SCORE = SCORE_PARTIAL_ITEM_NAME - 1;
    public static final int MAX_VECTOR_RERANK_BONUS = 15;

    private static final Pattern COMBINING_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SEPARATORS = Pattern.compile("[-_/]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private static final List<String> COMMON_PURCHASE_PREFIXES =
            List.of(
                    "licencas de ",
                    "licenca de ",
                    "assinatura de ",
                    "conta de ",
                    "unidades de ",
                    "unidade de ",
                    "equipamento ",
                    "compra de ");

    private static final Map<String, String> EXPLICIT_SINGULARS =
            Map.ofEntries(
                    Map.entry("monitores", "monitor"),
                    Map.entry("teclados", "teclado"),
                    Map.entry("notebooks", "notebook"),
                    Map.entry("licencas", "licenca"),
                    Map.entry("mouses", "mouse"),
                    Map.entry("cabos", "cabo"),
                    Map.entry("cadeiras", "cadeira"),
                    Map.entry("estacoes", "estacao"),
                    Map.entry("contas", "conta"),
                    Map.entry("itens", "item"),
                    Map.entry("unidades", "unidade"),
                    Map.entry("displays", "display"),
                    Map.entry("telas", "tela"),
                    Map.entry("laptops", "laptop"),
                    Map.entry("servicos", "servico"),
                    Map.entry("fones", "fone"),
                    Map.entry("webcams", "webcam"),
                    Map.entry("headsets", "headset"),
                    Map.entry("servidores", "servidor"),
                    Map.entry("computadores", "computador"),
                    Map.entry("adaptadores", "adaptador"),
                    Map.entry("roteadores", "roteador"),
                    Map.entry("projetores", "projetor"),
                    Map.entry("paineis", "painel"));

    private static final Set<String> PROTECTED_PLURAL_TOKENS =
            Set.of(
                    "windows",
                    "saas",
                    "aws",
                    "paas",
                    "iaas",
                    "linux",
                    "macos",
                    "ios",
                    "centos",
                    "dns",
                    "tls",
                    "https",
                    "ips",
                    "sms",
                    "cms",
                    "pos",
                    "status",
                    "devops",
                    "kubernetes",
                    "postgres",
                    "redis",
                    "minus",
                    "plus");

    private static final Map<String, String> PHRASE_ALIASES =
            Map.of(
                    "winserver", "windows server",
                    "windows server", "windows server",
                    "pc portatil", "notebook",
                    "jira", "jira software",
                    "trello", "trello gratuito");

    private static final Map<String, String> TOKEN_ALIASES =
            Map.of(
                    "tela", "monitor",
                    "display", "monitor",
                    "laptop", "notebook",
                    "winserver", "windows server");

    private static final Comparator<CatalogItemSnapshot> ALPHABETICAL_SNAPSHOT_ORDER =
            Comparator.comparing((CatalogItemSnapshot c) -> c.itemName().toLowerCase(Locale.ROOT))
                    .thenComparing(
                            CatalogItemSnapshot::id,
                            Comparator.nullsLast(Comparator.naturalOrder()));

    private static final Comparator<CatalogItemSnapshot> DEFAULT_SEARCH_SNAPSHOT_ORDER =
            Comparator.comparing(CatalogItemSnapshot::sanctioned)
                    .reversed()
                    .thenComparing(ALPHABETICAL_SNAPSHOT_ORDER);

    public record ScoredCatalogMatch(CatalogLookupResponse item, int score) {}

    /**
     * Immutable pre-normalized lexical metadata snapshot of {@link CatalogItem}. Never holds {@link
     * Quote}, {@link Supplier}, {@link InternalInventory}, or InfoSec validity state.
     */
    public record CatalogItemSnapshot(
            Long id,
            String itemName,
            ItemCategory category,
            String capabilityKey,
            BillingCycle billingCycle,
            DataClassification dataClassification,
            boolean sanctioned,
            String rawItemName,
            String rawCapabilityKey,
            String singularItemName,
            String singularCapabilityKey,
            List<String> itemTokens) {}

    private record SnapshotEntry(List<CatalogItemSnapshot> items, long expiresAtMillis) {}

    private record CatalogEnrichment(
            Map<Long, BigDecimal> minPriceByItemId,
            Map<Long, Long> activeQuotesByItemId,
            Map<Long, Integer> hardwareStockByItemId,
            Map<String, Integer> saasPoolByCapabilityKey) {}

    private record ScoredEntry(CatalogItemSnapshot snapshot, int score) {}

    private final CatalogItemRepository catalogItemRepository;
    private final SupplierRepository supplierRepository;
    private final QuoteRepository quoteRepository;
    private final InternalInventoryRepository inventoryRepository;
    private final PolicyService policyService;
    private final Clock clock;
    private final CatalogVectorSearchService vectorSearchService;
    private final AtomicLong generation = new AtomicLong(0L);
    private final Object snapshotLock = new Object();
    private volatile SnapshotEntry cachedSnapshot;

    public CatalogLookupService(
            CatalogItemRepository catalogItemRepository,
            SupplierRepository supplierRepository,
            QuoteRepository quoteRepository,
            InternalInventoryRepository inventoryRepository,
            PolicyService policyService,
            Clock clock) {
        this(
                catalogItemRepository,
                supplierRepository,
                quoteRepository,
                inventoryRepository,
                policyService,
                clock,
                CatalogVectorSearchService.disabled());
    }

    @Autowired
    public CatalogLookupService(
            CatalogItemRepository catalogItemRepository,
            SupplierRepository supplierRepository,
            QuoteRepository quoteRepository,
            InternalInventoryRepository inventoryRepository,
            PolicyService policyService,
            Clock clock,
            CatalogVectorSearchService vectorSearchService) {
        this.catalogItemRepository = catalogItemRepository;
        this.supplierRepository = supplierRepository;
        this.quoteRepository = quoteRepository;
        this.inventoryRepository = inventoryRepository;
        this.policyService = policyService;
        this.clock = clock;
        this.vectorSearchService =
                vectorSearchService != null
                        ? vectorSearchService
                        : CatalogVectorSearchService.disabled();
    }

    public void invalidateCatalogCache() {
        synchronized (snapshotLock) {
            generation.incrementAndGet();
            cachedSnapshot = null;
        }
    }

    @Transactional(readOnly = true)
    public List<CatalogItemSnapshot> getCatalogSnapshot() {
        return loadCatalogSnapshot();
    }

    @Transactional(readOnly = true)
    public List<CatalogLookupResponse> listCatalog(String query) {
        List<CatalogItemSnapshot> snapshot = loadCatalogSnapshot();

        if (query == null || query.isBlank()) {
            List<CatalogItemSnapshot> ordered =
                    snapshot.stream().sorted(ALPHABETICAL_SNAPSHOT_ORDER).toList();
            if (ordered.isEmpty()) {
                return List.of();
            }
            CatalogEnrichment enrichment = buildCatalogEnrichment(ordered);
            return ordered.stream().map(item -> toCatalogResponse(item, enrichment)).toList();
        }

        String rawNormalized = normalizeBasic(query);
        String searchNormalized = normalizeSearchTerm(query);
        List<String> queryTokens = tokenize(searchNormalized);

        List<ScoredEntry> matches =
                snapshot.stream()
                        .map(
                                item ->
                                        new ScoredEntry(
                                                item,
                                                scoreCatalogItem(
                                                        item,
                                                        rawNormalized,
                                                        searchNormalized,
                                                        queryTokens)))
                        .filter(entry -> entry.score() > 0)
                        .sorted(
                                Comparator.comparingInt(ScoredEntry::score)
                                        .reversed()
                                        .thenComparing(
                                                ScoredEntry::snapshot,
                                                DEFAULT_SEARCH_SNAPSHOT_ORDER))
                        .toList();
        if (matches.isEmpty()) {
            return List.of();
        }
        CatalogEnrichment enrichment =
                buildCatalogEnrichment(matches.stream().map(ScoredEntry::snapshot).toList());
        return matches.stream()
                .map(entry -> toCatalogResponse(entry.snapshot(), enrichment))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<CatalogLookupResponse> searchCatalogFlexible(String rawQuery, int limit) {
        return searchCatalogScored(rawQuery, limit).stream().map(ScoredCatalogMatch::item).toList();
    }

    @Transactional(readOnly = true)
    public List<ScoredCatalogMatch> searchCatalogScored(String rawQuery, int limit) {
        int effectiveLimit = normalizeLimit(limit);
        List<CatalogItemSnapshot> snapshot = loadCatalogSnapshot();

        if (rawQuery == null || rawQuery.isBlank()) {
            List<CatalogItemSnapshot> selected =
                    snapshot.stream()
                            .sorted(DEFAULT_SEARCH_SNAPSHOT_ORDER)
                            .limit(effectiveLimit)
                            .toList();
            if (selected.isEmpty()) {
                return List.of();
            }
            CatalogEnrichment enrichment = buildCatalogEnrichment(selected);
            return selected.stream()
                    .map(item -> new ScoredCatalogMatch(toCatalogResponse(item, enrichment), 0))
                    .toList();
        }

        String rawNormalized = normalizeBasic(rawQuery);
        String searchNormalized = normalizeSearchTerm(rawQuery);
        List<String> queryTokens = tokenize(searchNormalized);

        Map<Long, Double> vectorSimilarityByItemId = resolveVectorSimilarities(rawQuery);

        List<ScoredEntry> matches =
                snapshot.stream()
                        .map(
                                item -> {
                                    int lexicalScore =
                                            scoreCatalogItem(
                                                    item,
                                                    rawNormalized,
                                                    searchNormalized,
                                                    queryTokens);
                                    double vectorSimilarity =
                                            item.id() != null
                                                    ? vectorSimilarityByItemId.getOrDefault(
                                                            item.id(), 0.0)
                                                    : 0.0;
                                    int hybridScore =
                                            combineHybridScore(lexicalScore, vectorSimilarity);
                                    return new ScoredEntry(item, hybridScore);
                                })
                        .filter(entry -> entry.score() > 0)
                        .sorted(
                                Comparator.comparingInt(ScoredEntry::score)
                                        .reversed()
                                        .thenComparing(
                                                ScoredEntry::snapshot,
                                                DEFAULT_SEARCH_SNAPSHOT_ORDER))
                        .limit(effectiveLimit)
                        .toList();
        if (matches.isEmpty()) {
            return List.of();
        }
        CatalogEnrichment enrichment =
                buildCatalogEnrichment(matches.stream().map(ScoredEntry::snapshot).toList());
        return matches.stream()
                .map(
                        entry ->
                                new ScoredCatalogMatch(
                                        toCatalogResponse(entry.snapshot(), enrichment),
                                        entry.score()))
                .toList();
    }

    private Map<Long, Double> resolveVectorSimilarities(String rawQuery) {
        if (!vectorSearchService.isEnabled()) {
            return Map.of();
        }
        List<CatalogVectorSearchService.VectorCatalogMatch> matches =
                vectorSearchService.searchSimilar(rawQuery, MAX_SEARCH_LIMIT);
        if (matches.isEmpty()) {
            return Map.of();
        }
        Map<Long, Double> byId = new HashMap<>();
        for (CatalogVectorSearchService.VectorCatalogMatch match : matches) {
            if (match.catalogItemId() != null && match.similarity() > 0.0) {
                byId.merge(match.catalogItemId(), match.similarity(), Math::max);
            }
        }
        return byId;
    }

    static int combineHybridScore(int lexicalScore, double vectorSimilarity) {
        if (!Double.isFinite(vectorSimilarity) || vectorSimilarity <= 0.0) {
            return lexicalScore;
        }
        double clamped = Math.min(1.0, vectorSimilarity);
        if (lexicalScore >= SCORE_EXACT_CAPABILITY_KEY) {
            return lexicalScore;
        }
        if (lexicalScore > 0) {
            int bonus = (int) Math.round(clamped * MAX_VECTOR_RERANK_BONUS);
            int ceiling =
                    lexicalScore < SCORE_ALL_TOKENS_ITEM_NAME
                            ? SCORE_ALL_TOKENS_ITEM_NAME - 1
                            : SCORE_EXACT_CAPABILITY_KEY - 1;
            return Math.min(ceiling, lexicalScore + bonus);
        }
        return Math.max(1, Math.min(MAX_VECTOR_ONLY_SCORE, (int) Math.round(clamped * 49.0)));
    }

    @Transactional(readOnly = true)
    public List<CatalogLookupResponse> findSanctionedByCategory(ItemCategory category, int limit) {
        int effectiveLimit = limit <= 0 ? 3 : Math.min(limit, MAX_SEARCH_LIMIT);
        List<CatalogItemSnapshot> selected =
                loadCatalogSnapshot().stream()
                        .filter(item -> item.sanctioned() && item.category() == category)
                        .sorted(ALPHABETICAL_SNAPSHOT_ORDER)
                        .limit(effectiveLimit)
                        .toList();
        if (selected.isEmpty()) {
            return List.of();
        }
        CatalogEnrichment enrichment = buildCatalogEnrichment(selected);
        return selected.stream().map(item -> toCatalogResponse(item, enrichment)).toList();
    }

    @Transactional(readOnly = true)
    public Optional<CatalogLookupResponse> lookupByItemId(Long itemId) {
        if (itemId == null) {
            return Optional.empty();
        }
        return catalogItemRepository
                .findById(itemId)
                .map(
                        item -> {
                            CatalogItemSnapshot snapshot = toCatalogItemSnapshot(item);
                            CatalogEnrichment enrichment = buildItemEnrichment(snapshot);
                            return toCatalogResponse(snapshot, enrichment);
                        });
    }

    public String normalizeSearchTerm(String raw) {
        String basic = normalizeBasic(raw);
        if (basic.isEmpty()) {
            return "";
        }

        String stripped = stripPurchasePrefix(basic);
        String phraseAlias = PHRASE_ALIASES.get(stripped);
        if (phraseAlias != null) {
            return phraseAlias;
        }

        String singularAndAliased =
                tokenize(stripped).stream()
                        .map(CatalogLookupService::singularizeToken)
                        .map(token -> TOKEN_ALIASES.getOrDefault(token, token))
                        .collect(Collectors.joining(" "));

        return PHRASE_ALIASES.getOrDefault(singularAndAliased, singularAndAliased);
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

        List<Supplier> suppliers =
                status != null
                        ? supplierRepository.findByStatus(status)
                        : supplierRepository.findAll();

        return suppliers.stream()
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

    private List<CatalogItemSnapshot> loadCatalogSnapshot() {
        long nowMillis = clock.millis();
        SnapshotEntry current = cachedSnapshot;
        if (current != null && nowMillis < current.expiresAtMillis()) {
            return current.items();
        }
        long observedGeneration = generation.get();
        List<CatalogItemSnapshot> loaded =
                catalogItemRepository.findAll().stream()
                        .map(CatalogLookupService::toCatalogItemSnapshot)
                        .toList();
        SnapshotEntry candidate =
                new SnapshotEntry(List.copyOf(loaded), nowMillis + CATALOG_SNAPSHOT_TTL_MILLIS);
        synchronized (snapshotLock) {
            if (generation.get() == observedGeneration) {
                cachedSnapshot = candidate;
                return candidate.items();
            }
            SnapshotEntry latest = cachedSnapshot;
            if (latest != null && clock.millis() < latest.expiresAtMillis()) {
                return latest.items();
            }
        }
        return loaded;
    }

    private static CatalogItemSnapshot toCatalogItemSnapshot(CatalogItem item) {
        String rawItemName = normalizeBasic(item.getItemName());
        String rawCapabilityKey = normalizeBasic(item.getCapabilityKey());
        String singularItemName = singularizePhrase(rawItemName);
        String singularCapabilityKey = singularizePhrase(rawCapabilityKey);
        List<String> itemTokens = List.copyOf(tokenize(singularItemName));
        return new CatalogItemSnapshot(
                item.getId(),
                item.getItemName(),
                item.getCategory(),
                item.getCapabilityKey(),
                item.getBillingCycle(),
                item.getDataClassification(),
                item.isSanctioned(),
                rawItemName,
                rawCapabilityKey,
                singularItemName,
                singularCapabilityKey,
                itemTokens);
    }

    private CatalogEnrichment buildItemEnrichment(CatalogItemSnapshot item) {
        Long itemId = item.id();
        Map<Long, BigDecimal> minPriceByItemId = new HashMap<>();
        Map<Long, Long> activeQuotesByItemId = new HashMap<>();
        LocalDate todayUtc = LocalDate.now(clock);

        if (itemId != null) {
            accumulateQuoteEnrichment(
                    quoteRepository.findByCatalogItemIdAndSupplierStatus(
                            itemId, SupplierStatus.ACTIVE),
                    todayUtc,
                    minPriceByItemId,
                    activeQuotesByItemId);
        }

        Map<Long, Integer> hardwareStockByItemId = new HashMap<>();
        Map<String, Integer> saasPoolByCapabilityKey = new HashMap<>();
        if (inventoryRepository != null) {
            if ((item.category() == ItemCategory.HARDWARE
                            || item.category() == ItemCategory.PERIPHERAL)
                    && itemId != null) {
                accumulateHardwareStock(
                        inventoryRepository
                                .findByCatalogItemIdAndInventoryTypeAndAvailableQuantityGreaterThan(
                                        itemId, InventoryType.HARDWARE_STOCK, 0),
                        hardwareStockByItemId);
            } else if (item.category() == ItemCategory.SAAS
                    && item.sanctioned()
                    && item.capabilityKey() != null) {
                accumulateSaasPool(
                        inventoryRepository
                                .findByCapabilityKeyAndInventoryTypeAndAvailableQuantityGreaterThan(
                                        item.capabilityKey(), InventoryType.SAAS_LICENSE_POOL, 0),
                        saasPoolByCapabilityKey);
            }
        }

        return new CatalogEnrichment(
                minPriceByItemId,
                activeQuotesByItemId,
                hardwareStockByItemId,
                saasPoolByCapabilityKey);
    }

    private CatalogEnrichment buildCatalogEnrichment(Collection<CatalogItemSnapshot> targetItems) {
        Map<Long, BigDecimal> minPriceByItemId = new HashMap<>();
        Map<Long, Long> activeQuotesByItemId = new HashMap<>();
        LocalDate todayUtc = LocalDate.now(clock);

        List<Quote> activeQuotes;
        if (targetItems.size() == 1) {
            Long singleId = targetItems.iterator().next().id();
            activeQuotes =
                    singleId != null
                            ? quoteRepository.findByCatalogItemIdAndSupplierStatus(
                                    singleId, SupplierStatus.ACTIVE)
                            : List.of();
        } else {
            activeQuotes = quoteRepository.findAllBySupplierStatus(SupplierStatus.ACTIVE);
        }
        accumulateQuoteEnrichment(activeQuotes, todayUtc, minPriceByItemId, activeQuotesByItemId);

        Map<Long, Integer> hardwareStockByItemId = new HashMap<>();
        Map<String, Integer> saasPoolByCapabilityKey = new HashMap<>();
        if (inventoryRepository != null) {
            Set<Long> hardwareIds = new HashSet<>();
            Set<String> saasCapKeys = new HashSet<>();
            for (CatalogItemSnapshot item : targetItems) {
                if ((item.category() == ItemCategory.HARDWARE
                                || item.category() == ItemCategory.PERIPHERAL)
                        && item.id() != null) {
                    hardwareIds.add(item.id());
                } else if (item.category() == ItemCategory.SAAS
                        && item.sanctioned()
                        && item.capabilityKey() != null) {
                    saasCapKeys.add(item.capabilityKey());
                }
            }
            if (!hardwareIds.isEmpty()) {
                accumulateHardwareStock(
                        inventoryRepository
                                .findByCatalogItemIdInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                        hardwareIds, InventoryType.HARDWARE_STOCK, 0),
                        hardwareStockByItemId);
            }
            if (!saasCapKeys.isEmpty()) {
                accumulateSaasPool(
                        inventoryRepository
                                .findByCapabilityKeyInAndInventoryTypeAndAvailableQuantityGreaterThan(
                                        saasCapKeys, InventoryType.SAAS_LICENSE_POOL, 0),
                        saasPoolByCapabilityKey);
            }
        }

        return new CatalogEnrichment(
                minPriceByItemId,
                activeQuotesByItemId,
                hardwareStockByItemId,
                saasPoolByCapabilityKey);
    }

    private void accumulateQuoteEnrichment(
            List<Quote> quotes,
            LocalDate todayUtc,
            Map<Long, BigDecimal> minPriceByItemId,
            Map<Long, Long> activeQuotesByItemId) {
        for (Quote quote : quotes) {
            CatalogItem item = quote.getCatalogItem();
            Long itemId = item.getId();
            if (itemId == null) {
                continue;
            }
            activeQuotesByItemId.merge(itemId, 1L, Long::sum);
            if (!policyService.isInfosecCompliant(
                    quote.getSupplier(),
                    item.getCategory(),
                    item.getDataClassification(),
                    todayUtc)) {
                continue;
            }
            minPriceByItemId.merge(
                    itemId,
                    quote.getUnitPrice(),
                    (existing, candidate) ->
                            candidate.compareTo(existing) < 0 ? candidate : existing);
        }
    }

    private static void accumulateHardwareStock(
            List<InternalInventory> lots, Map<Long, Integer> hardwareStockByItemId) {
        for (InternalInventory inv : lots) {
            int qty = inv.getAvailableQuantity() != null ? inv.getAvailableQuantity() : 0;
            if (qty > 0
                    && inv.getInventoryType() == InventoryType.HARDWARE_STOCK
                    && inv.getCatalogItemId() != null) {
                hardwareStockByItemId.merge(inv.getCatalogItemId(), qty, Integer::sum);
            }
        }
    }

    private static void accumulateSaasPool(
            List<InternalInventory> lots, Map<String, Integer> saasPoolByCapabilityKey) {
        for (InternalInventory inv : lots) {
            int qty = inv.getAvailableQuantity() != null ? inv.getAvailableQuantity() : 0;
            if (qty > 0
                    && inv.getInventoryType() == InventoryType.SAAS_LICENSE_POOL
                    && inv.getCapabilityKey() != null) {
                saasPoolByCapabilityKey.merge(inv.getCapabilityKey(), qty, Integer::sum);
            }
        }
    }

    private CatalogLookupResponse toCatalogResponse(
            CatalogItemSnapshot item, CatalogEnrichment enrichment) {
        Long itemId = item.id();
        BigDecimal referencePrice =
                itemId != null ? enrichment.minPriceByItemId().get(itemId) : null;
        long activeQuotes =
                itemId != null ? enrichment.activeQuotesByItemId().getOrDefault(itemId, 0L) : 0L;
        int internalStock =
                resolveAvailableInternalQuantity(
                        item,
                        enrichment.hardwareStockByItemId(),
                        enrichment.saasPoolByCapabilityKey());
        ExpenseType expenseType = resolveReferenceExpenseType(item.category(), referencePrice);
        return new CatalogLookupResponse(
                itemId,
                item.itemName(),
                item.category(),
                item.capabilityKey(),
                item.billingCycle(),
                item.dataClassification(),
                item.sanctioned(),
                referencePrice,
                expenseType,
                internalStock,
                activeQuotes);
    }

    private int scoreCatalogItem(
            CatalogItemSnapshot item,
            String rawQueryNormalized,
            String searchQueryNormalized,
            List<String> queryTokens) {
        if (searchQueryNormalized.isEmpty() && rawQueryNormalized.isEmpty()) {
            return 0;
        }
        String rawItemName = item.rawItemName();
        String rawCapabilityKey = item.rawCapabilityKey();
        String singularItemName = item.singularItemName();
        String singularCapabilityKey = item.singularCapabilityKey();

        if ((!rawQueryNormalized.isEmpty() && rawQueryNormalized.equals(rawItemName))
                || (!searchQueryNormalized.isEmpty()
                        && (searchQueryNormalized.equals(rawItemName)
                                || searchQueryNormalized.equals(singularItemName)))) {
            return SCORE_EXACT_ITEM_NAME;
        }
        if ((!rawQueryNormalized.isEmpty() && rawQueryNormalized.equals(rawCapabilityKey))
                || (!searchQueryNormalized.isEmpty()
                        && (searchQueryNormalized.equals(rawCapabilityKey)
                                || searchQueryNormalized.equals(singularCapabilityKey)))) {
            return SCORE_EXACT_CAPABILITY_KEY;
        }

        List<String> itemTokens = item.itemTokens();
        if (!queryTokens.isEmpty() && queryTokens.stream().allMatch(itemTokens::contains)) {
            return SCORE_ALL_TOKENS_ITEM_NAME;
        }

        List<String> meaningfulTokens = queryTokens.stream().filter(t -> t.length() >= 3).toList();
        if (!meaningfulTokens.isEmpty()
                && meaningfulTokens.stream()
                        .allMatch(
                                token -> containsTokenPrefixOrSubstring(rawCapabilityKey, token))) {
            return SCORE_PARTIAL_CAPABILITY_KEY;
        }
        if (!meaningfulTokens.isEmpty()
                && meaningfulTokens.stream()
                        .allMatch(token -> containsTokenPrefixOrSubstring(rawItemName, token))) {
            return SCORE_PARTIAL_ITEM_NAME;
        }
        return 0;
    }

    private static boolean containsTokenPrefixOrSubstring(String haystack, String token) {
        return haystack.contains(token);
    }

    private static int normalizeLimit(int limit) {
        if (limit <= 0) {
            return DEFAULT_SEARCH_LIMIT;
        }
        return Math.min(limit, MAX_SEARCH_LIMIT);
    }

    private static String normalizeBasic(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        String nfd = Normalizer.normalize(lower, Normalizer.Form.NFD);
        String withoutAccents = COMBINING_MARKS.matcher(nfd).replaceAll("");
        String withSpaces = SEPARATORS.matcher(withoutAccents).replaceAll(" ");
        return WHITESPACE.matcher(withSpaces).replaceAll(" ").trim();
    }

    private static String stripPurchasePrefix(String text) {
        for (String prefix : COMMON_PURCHASE_PREFIXES) {
            if (text.startsWith(prefix)) {
                return text.substring(prefix.length()).trim();
            }
        }
        return text;
    }

    private static String singularizePhrase(String normalizedPhrase) {
        if (normalizedPhrase.isEmpty()) {
            return "";
        }
        return tokenize(normalizedPhrase).stream()
                .map(CatalogLookupService::singularizeToken)
                .collect(Collectors.joining(" "));
    }

    private static String singularizeToken(String token) {
        if (token.isEmpty()) {
            return token;
        }
        String explicit = EXPLICIT_SINGULARS.get(token);
        if (explicit != null) {
            return explicit;
        }
        if (PROTECTED_PLURAL_TOKENS.contains(token)) {
            return token;
        }
        int len = token.length();
        if (len > 4 && token.endsWith("oes")) {
            return token.substring(0, len - 3) + "ao";
        }
        if (len > 4 && token.endsWith("res")) {
            return token.substring(0, len - 2);
        }
        if (len > 4 && token.endsWith("ses")) {
            return token.substring(0, len - 1);
        }
        if (len > 3
                && token.endsWith("s")
                && !token.endsWith("ss")
                && !token.endsWith("us")
                && !token.endsWith("is")) {
            return token.substring(0, len - 1);
        }
        return token;
    }

    private static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        return Arrays.stream(WHITESPACE.split(text.trim()))
                .filter(token -> !token.isEmpty())
                .toList();
    }

    private int resolveAvailableInternalQuantity(
            CatalogItemSnapshot item,
            Map<Long, Integer> hardwareStockByItemId,
            Map<String, Integer> saasPoolByCapabilityKey) {
        if (item.category() == ItemCategory.HARDWARE
                || item.category() == ItemCategory.PERIPHERAL) {
            return item.id() != null ? hardwareStockByItemId.getOrDefault(item.id(), 0) : 0;
        }
        if (item.category() == ItemCategory.SAAS) {
            if (!item.sanctioned()) {
                return 0;
            }
            return item.capabilityKey() != null
                    ? saasPoolByCapabilityKey.getOrDefault(item.capabilityKey(), 0)
                    : 0;
        }
        return 0;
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
        String normalized = normalizeBasic(query);
        return normalized.isEmpty() ? null : normalized;
    }

    private boolean matchesSupplierQuery(Supplier supplier, String normalizedQuery) {
        if (normalizedQuery == null) {
            return true;
        }
        return normalizeBasic(supplier.getName()).contains(normalizedQuery);
    }
}
