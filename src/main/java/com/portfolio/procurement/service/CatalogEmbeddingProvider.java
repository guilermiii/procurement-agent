package com.portfolio.procurement.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * Abstraction over embedding generation for catalog items. Implementations are selected via {@code
 * procurement.embeddings.enabled} so CI stays zero-cost when disabled.
 */
public interface CatalogEmbeddingProvider {

    /**
     * Generates an embedding vector for the given canonical text, or {@link Optional#empty()} when
     * embedding generation is disabled or unavailable.
     */
    Optional<float[]> embed(String text);

    /**
     * Generates embedding vectors for a batch of canonical texts in the same order as {@code
     * texts}. Defaults to sequential {@link #embed(String)} calls with per-item error isolation for
     * legacy implementations and tests.
     */
    default List<Optional<float[]>> embedBatch(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<Optional<float[]>> results = new ArrayList<>(texts.size());
        for (String text : texts) {
            try {
                results.add(embed(text));
            } catch (RuntimeException ex) {
                results.add(Optional.empty());
            }
        }
        return results;
    }

    /** Returns the identifier of the embedding model associated with produced vectors. */
    String model();
}
