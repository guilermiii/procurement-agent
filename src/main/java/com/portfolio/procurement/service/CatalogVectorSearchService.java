package com.portfolio.procurement.service;

import com.portfolio.procurement.config.CatalogEmbeddingProperties;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Feature-flagged pgvector similarity search service for hybrid catalog ranking (PROCU-42 /
 * RF-10B). Automatically falls back to an empty list when disabled, unavailable, or on any upstream
 * embedding/database error so callers degrade gracefully to deterministic lexical search.
 */
@Service
public class CatalogVectorSearchService {

    public static final double DEFAULT_MIN_SIMILARITY = 0.35;

    private static final Logger log = LoggerFactory.getLogger(CatalogVectorSearchService.class);

    public record VectorCatalogMatch(Long catalogItemId, double similarity) {}

    private static final double MAX_COSINE_DISTANCE = 1.0 - DEFAULT_MIN_SIMILARITY;

    private static final String COSINE_SIMILARITY_SQL =
            "SELECT id, (1 - (embedding <=> ?::vector)) AS similarity "
                    + "FROM catalog_items "
                    + "WHERE embedding IS NOT NULL "
                    + "AND (embedding <=> ?::vector) <= ? "
                    + "ORDER BY embedding <=> ?::vector ASC "
                    + "LIMIT ?";

    private final CatalogEmbeddingProperties properties;
    private final CatalogEmbeddingProvider embeddingProvider;
    private final JdbcTemplate jdbcTemplate;

    public CatalogVectorSearchService(
            CatalogEmbeddingProperties properties,
            CatalogEmbeddingProvider embeddingProvider,
            JdbcTemplate jdbcTemplate) {
        this.properties = properties;
        this.embeddingProvider = embeddingProvider;
        this.jdbcTemplate = jdbcTemplate;
    }

    public static CatalogVectorSearchService disabled() {
        return new CatalogVectorSearchService(CatalogEmbeddingProperties.disabled(), null, null);
    }

    public boolean isEnabled() {
        return properties.enabled() && embeddingProvider != null && jdbcTemplate != null;
    }

    /**
     * Returns up to {@code limit} catalog items ordered by cosine similarity descending, filtered
     * by {@link #DEFAULT_MIN_SIMILARITY}. Never throws on provider or database errors.
     */
    public List<VectorCatalogMatch> searchSimilar(String rawQuery, int limit) {
        if (!isEnabled() || rawQuery == null || rawQuery.isBlank() || limit <= 0) {
            return List.of();
        }
        String query = rawQuery.trim();
        Optional<float[]> maybeVector;
        try {
            maybeVector = embeddingProvider.embed(query);
        } catch (RuntimeException ex) {
            log.warn(
                    "Falling back to lexical catalog search; embedding provider failed: {}",
                    ex.getMessage());
            return List.of();
        }
        if (maybeVector.isEmpty()) {
            return List.of();
        }

        String literal;
        try {
            literal =
                    CatalogEmbeddingIndexService.formatVectorLiteral(
                            maybeVector.get(), properties.dimensions());
        } catch (IllegalArgumentException ex) {
            log.warn(
                    "Falling back to lexical catalog search; invalid query embedding vector: {}",
                    ex.getMessage());
            return List.of();
        }

        try {
            List<VectorCatalogMatch> rows =
                    jdbcTemplate.query(
                            COSINE_SIMILARITY_SQL,
                            (rs, rowNum) ->
                                    new VectorCatalogMatch(
                                            rs.getLong("id"), rs.getDouble("similarity")),
                            literal,
                            literal,
                            MAX_COSINE_DISTANCE,
                            literal,
                            limit);
            return rows.stream()
                    .filter(
                            m ->
                                    m.catalogItemId() != null
                                            && Double.isFinite(m.similarity())
                                            && m.similarity() >= DEFAULT_MIN_SIMILARITY)
                    .toList();
        } catch (RuntimeException ex) {
            log.warn(
                    "Falling back to lexical catalog search; pgvector query failed: {}",
                    ex.getMessage());
            return List.of();
        }
    }

    /**
     * Computes cosine similarity between two equal-length vectors, returning 0 on degenerate input.
     */
    public static double cosineSimilarity(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) {
            return 0.0;
        }
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            double va = a[i];
            double vb = b[i];
            dot += va * vb;
            normA += va * va;
            normB += vb * vb;
        }
        if (normA == 0.0 || normB == 0.0) {
            return 0.0;
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
