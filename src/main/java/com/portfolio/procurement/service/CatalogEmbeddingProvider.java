package com.portfolio.procurement.service;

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

    /** Returns the identifier of the embedding model associated with produced vectors. */
    String model();
}
