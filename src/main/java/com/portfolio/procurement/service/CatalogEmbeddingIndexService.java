package com.portfolio.procurement.service;

import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import com.portfolio.procurement.model.CatalogItem;
import com.portfolio.procurement.repository.CatalogItemRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Feature-flagged indexing service that writes pgvector embeddings to {@code catalog_items} via
 * {@link JdbcTemplate}. Keeps JPA entities free from custom vector column mappings and guarantees
 * zero cost when {@code procurement.embeddings.enabled=false}.
 */
@Service
public class CatalogEmbeddingIndexService {

    private static final Logger log = LoggerFactory.getLogger(CatalogEmbeddingIndexService.class);

    private final CatalogEmbeddingProperties properties;
    private final CatalogEmbeddingProvider embeddingProvider;
    private final CatalogItemRepository catalogItemRepository;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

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

    public boolean isEnabled() {
        return properties.enabled();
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
     * embedding IS NULL}. Safe to run repeatedly; returns the count of updated rows.
     */
    public int reindexMissingEmbeddings() {
        if (!properties.enabled()) {
            return 0;
        }
        List<Long> missingIds =
                jdbcTemplate.queryForList(
                        "SELECT id FROM catalog_items WHERE embedding IS NULL ORDER BY id ASC LIMIT ?",
                        Long.class,
                        properties.batchSize());

        int indexed = 0;
        for (Long id : missingIds) {
            try {
                if (indexCatalogItem(id)) {
                    indexed++;
                }
            } catch (RuntimeException ex) {
                log.warn(
                        "Skipping catalog item id={} during batch embedding reindex: {}",
                        id,
                        ex.getMessage());
            }
        }
        if (indexed > 0) {
            log.info(
                    "Indexed {} catalog item embedding(s) using model={}",
                    indexed,
                    embeddingProvider.model());
        }
        return indexed;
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
                        "UPDATE catalog_items SET embedding = ?::vector, embedding_model = ?, embedding_updated_at = ? WHERE id = ?",
                        literal,
                        embeddingProvider.model(),
                        now,
                        item.getId());
        return updated > 0;
    }
}
