package com.portfolio.procurement.service;

import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.repository.CatalogItemRepository;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Feature-flagged indexing service that writes pgvector embeddings to {@code catalog_items} via
 * {@link JdbcTemplate}. Keeps JPA entities free from custom vector column mappings and guarantees
 * zero cost when {@code procurement.embeddings.enabled=false}.
 */
@Service
public class CatalogEmbeddingIndexService implements InitializingBean {

    public static final int SCHEMA_VECTOR_DIMENSIONS =
            CatalogEmbeddingProperties.DEFAULT_DIMENSIONS;

    private static final String UPDATE_EMBEDDING_SQL =
            "UPDATE catalog_items SET embedding = ?::vector, embedding_model = ?, embedding_updated_at = ? WHERE id = ?";

    private static final Logger log = LoggerFactory.getLogger(CatalogEmbeddingIndexService.class);

    private final CatalogEmbeddingProperties properties;
    private final CatalogEmbeddingProvider embeddingProvider;
    private final CatalogItemRepository catalogItemRepository;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;
    private final AtomicLong reindexCursorId = new AtomicLong(0L);
    private final AtomicBoolean reindexing = new AtomicBoolean(false);

    public CatalogEmbeddingIndexService(
            CatalogEmbeddingProperties properties,
            CatalogEmbeddingProvider embeddingProvider,
            CatalogItemRepository catalogItemRepository,
            JdbcTemplate jdbcTemplate,
            Clock clock) {
        this.properties = properties;
        this.embeddingProvider = embeddingProvider;
        this.catalogItemRepository = catalogItemRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @Override
    public void afterPropertiesSet() {
        if (properties.enabled() && properties.dimensions() != SCHEMA_VECTOR_DIMENSIONS) {
            throw new IllegalStateException(
                    "procurement.embeddings.dimensions ("
                            + properties.dimensions()
                            + ") must match catalog_items.embedding vector("
                            + SCHEMA_VECTOR_DIMENSIONS
                            + ") schema");
        }
    }

    public boolean isEnabled() {
        return properties.enabled();
    }

    public String currentModel() {
        return embeddingProvider.model();
    }

    /**
     * Generates and persists the embedding vector for a single catalog item when feature flag is
     * enabled. Returns {@code true} if the embedding row was updated.
     */
    public boolean indexCatalogItem(Long catalogItemId) {
        if (!properties.enabled() || catalogItemId == null) {
            return false;
        }
        Optional<CatalogItem> maybeItem = catalogItemRepository.findById(catalogItemId);
        if (maybeItem.isEmpty()) {
            log.warn("Catalog item not found for embedding indexing id={}", catalogItemId);
            return false;
        }
        return persistEmbeddingForItem(maybeItem.get());
    }

    /**
     * Best-effort indexing wrapper used by write hooks so embedding failures never block master
     * data creation.
     */
    public void indexCatalogItemSafely(Long catalogItemId) {
        if (!properties.enabled() || catalogItemId == null) {
            return;
        }
        try {
            indexCatalogItem(catalogItemId);
        } catch (RuntimeException ex) {
            log.warn(
                    "Failed to index embedding for catalog item id={}: {}",
                    catalogItemId,
                    ex.getMessage());
        }
    }

    /**
     * Idempotently indexes up to {@code batchSize} catalog items that currently have {@code
     * embedding IS NULL}, advancing an in-memory ID cursor so persistently failing rows cannot
     * starve newer items. Wraps around to {@code 0} once the tail is reached so transient failures
     * are retried on subsequent cycles.
     */
    @Scheduled(
            initialDelayString = "${procurement.embeddings.reindex-initial-delay:PT1H}",
            fixedDelayString = "${procurement.embeddings.reindex-interval:PT1H}")
    public int reindexMissingEmbeddings() {
        if (!properties.enabled()) {
            return 0;
        }
        if (!reindexing.compareAndSet(false, true)) {
            log.info(
                    "Skipping catalog embedding reindex because another run is already in progress");
            return 0;
        }
        try {
            long cursor = reindexCursorId.get();
            List<Long> missingIds =
                    jdbcTemplate.queryForList(
                            "SELECT id FROM catalog_items WHERE embedding IS NULL AND id > ? ORDER BY id ASC LIMIT ?",
                            Long.class,
                            cursor,
                            properties.batchSize());
            if (missingIds.isEmpty() && cursor > 0L) {
                reindexCursorId.set(0L);
                missingIds =
                        jdbcTemplate.queryForList(
                                "SELECT id FROM catalog_items WHERE embedding IS NULL AND id > ? ORDER BY id ASC LIMIT ?",
                                Long.class,
                                0L,
                                properties.batchSize());
            }

            int indexed = 0;
            if (!missingIds.isEmpty()) {
                List<CatalogItem> loadedItems = catalogItemRepository.findAllById(missingIds);
                Map<Long, CatalogItem> itemsById = new HashMap<>(loadedItems.size());
                for (CatalogItem item : loadedItems) {
                    if (item != null && item.getId() != null) {
                        itemsById.put(item.getId(), item);
                    }
                }

                List<CatalogItem> orderedItems = new ArrayList<>(itemsById.size());
                List<String> texts = new ArrayList<>(itemsById.size());
                for (Long id : missingIds) {
                    CatalogItem item = itemsById.get(id);
                    if (item != null) {
                        orderedItems.add(item);
                        texts.add(buildCanonicalText(item));
                    }
                }

                if (!orderedItems.isEmpty()) {
                    indexed = indexBatchItems(orderedItems, texts);
                }
                reindexCursorId.set(missingIds.getLast());
            }
            if (indexed > 0) {
                log.info(
                        "Indexed {} catalog item embedding(s) using model={}",
                        indexed,
                        embeddingProvider.model());
            }
            return indexed;
        } finally {
            reindexing.set(false);
        }
    }

    static String buildCanonicalText(CatalogItem item) {
        return item.getItemName()
                + " | category="
                + item.getCategory().name()
                + " | capability="
                + item.getCapabilityKey()
                + " | billing="
                + item.getBillingCycle().name()
                + " | classification="
                + item.getDataClassification().name()
                + " | sanctioned="
                + item.isSanctioned();
    }

    static String formatVectorLiteral(float[] vector, int expectedDimensions) {
        if (vector == null || vector.length != expectedDimensions) {
            int actual = vector == null ? 0 : vector.length;
            throw new IllegalArgumentException(
                    "Embedding dimension mismatch: expected "
                            + expectedDimensions
                            + " but got "
                            + actual);
        }
        StringBuilder sb = new StringBuilder(vector.length * 6 + 2);
        sb.append('[');
        for (int i = 0; i < vector.length; i++) {
            float value = vector[i];
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException(
                        "Embedding vector contains non-finite value at index " + i);
            }
            if (i > 0) {
                sb.append(',');
            }
            sb.append(Float.toString(value));
        }
        sb.append(']');
        return sb.toString();
    }

    private int indexBatchItems(List<CatalogItem> orderedItems, List<String> texts) {
        List<Optional<float[]>> batchVectors;
        try {
            batchVectors = embeddingProvider.embedBatch(texts);
        } catch (RuntimeException ex) {
            log.warn(
                    "Skipping batch of {} catalog item(s) during embedding reindex: {}",
                    orderedItems.size(),
                    ex.getMessage());
            return 0;
        }
        if (batchVectors == null || batchVectors.size() != orderedItems.size()) {
            log.warn(
                    "Skipping batch of {} catalog item(s) during embedding reindex due to mismatched response size={}",
                    orderedItems.size(),
                    batchVectors == null ? -1 : batchVectors.size());
            return 0;
        }

        String model = embeddingProvider.model();
        Timestamp now = Timestamp.from(Instant.now(clock));
        List<Object[]> batchArgs = new ArrayList<>(orderedItems.size());
        for (int i = 0; i < orderedItems.size(); i++) {
            CatalogItem item = orderedItems.get(i);
            Optional<float[]> maybeVector = batchVectors.get(i);
            if (maybeVector == null || maybeVector.isEmpty()) {
                continue;
            }
            try {
                String literal = formatVectorLiteral(maybeVector.get(), properties.dimensions());
                batchArgs.add(new Object[] {literal, model, now, item.getId()});
            } catch (IllegalArgumentException ex) {
                log.warn(
                        "Skipping catalog item id={} during batch embedding reindex due to invalid vector: {}",
                        item.getId(),
                        ex.getMessage());
            }
        }
        if (batchArgs.isEmpty()) {
            return 0;
        }

        int[] updatedRows = jdbcTemplate.batchUpdate(UPDATE_EMBEDDING_SQL, batchArgs);
        int indexed = 0;
        for (int count : updatedRows) {
            if (count > 0 || count == Statement.SUCCESS_NO_INFO) {
                indexed++;
            }
        }
        return indexed;
    }

    private boolean persistEmbeddingForItem(CatalogItem item) {
        String canonicalText = buildCanonicalText(item);
        Optional<float[]> maybeVector = embeddingProvider.embed(canonicalText);
        if (maybeVector.isEmpty()) {
            return false;
        }
        String literal = formatVectorLiteral(maybeVector.get(), properties.dimensions());
        Timestamp now = Timestamp.from(Instant.now(clock));
        int updated =
                jdbcTemplate.update(
                        UPDATE_EMBEDDING_SQL,
                        literal,
                        embeddingProvider.model(),
                        now,
                        item.getId());
        return updated > 0;
    }
}
